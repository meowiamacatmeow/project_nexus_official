package com.example.nexus.models

import com.example.nexus.device.DeviceHardwareSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class ModelFit(val label: String) {
    SMOOTH("SMOOTH"),
    TIGHT("TIGHT"),
    INCOMPATIBLE("INCOMPATIBLE")
}

enum class DownloadStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED
}

enum class ShaStatus {
    COMPUTED,
    VERIFIED,
    MISMATCH
}

data class ShaVerification(
    val sha256: String,
    val status: ShaStatus
)

data class GgufModelSpec(
    val id: String,
    val name: String,
    val repo: String,
    val filename: String,
    val downloadUrl: String,
    val sizeMb: Long,
    val minFreeRamMb: Long,
    val recommendedRamMb: Long,
    val capabilityTier: Int, // Higher = smarter
    val description: String,
    val sha256: String = ""
)

data class EvaluatedModel(
    val spec: GgufModelSpec,
    val fit: ModelFit,
    val fitReason: String,
    val isRecommended: Boolean,
    val installedFile: File?,
    val installedBytes: Long,
    val partialBytes: Long,
    val downloadStatus: DownloadStatus,
    val progressPercent: Int,
    val verifiedSha256: String?,
    val shaStatus: ShaStatus? = null
)

data class LlamaServerStatus(
    val running: Boolean,
    val endpoint: String,
    val message: String
)

class ModelManager(
    private val modelsDir: File
) {
    init {
        if (!modelsDir.exists()) modelsDir.mkdirs()
    }

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val healthClient = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .build()

    private val _customModels = MutableStateFlow<List<GgufModelSpec>>(emptyList())
    val customModels: StateFlow<List<GgufModelSpec>> = _customModels.asStateFlow()

    private val _activeStatuses = MutableStateFlow<Map<String, Pair<DownloadStatus, Int>>>(emptyMap())
    val activeStatuses: StateFlow<Map<String, Pair<DownloadStatus, Int>>> = _activeStatuses.asStateFlow()

    private val _verifiedHashes = MutableStateFlow<Map<String, ShaVerification>>(emptyMap())
    val verifiedHashes: StateFlow<Map<String, ShaVerification>> = _verifiedHashes.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val canceledIds = ConcurrentHashMap.newKeySet<String>()

    val modelsDirectoryPath: String
        get() = modelsDir.absolutePath

    fun clearError() {
        _lastError.value = null
    }

    fun catalog(): List<GgufModelSpec> = DEFAULT_CATALOG + _customModels.value

    fun hasRegisteredLocalModel(): Boolean {
        val dirFiles = modelsDir.listFiles().orEmpty()
        return dirFiles.any { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) && it.length() > 0L }
    }

    fun getInstalledModelFile(filename: String): File? {
        if (filename.isBlank()) return null
        return runCatching { resolveSafeModelFile(filename) }
            .getOrNull()
            ?.takeIf { it.isFile && it.length() > 0L }
    }

    fun resolveSafeModelFile(filename: String): File {
        val sanitized = sanitizeFilename(filename)
        val candidate = File(modelsDir, sanitized)
        val rootCanon = modelsDir.canonicalPath
        val candCanon = candidate.canonicalPath
        if (!candCanon.startsWith(rootCanon + File.separator)) {
            throw SecurityException("Model filename escapes models directory: '$filename'")
        }
        return candidate
    }

    fun addCustomDirectUrl(
        name: String,
        url: String,
        sizeMb: Long,
        minRamMb: Long,
        expectedSha256: String = ""
    ): GgufModelSpec? {
        val cleanUrl = url.trim()
        if (!isAllowedDownloadUrl(cleanUrl)) {
            _lastError.value = "Only HTTPS URLs (or loopback http://127.0.0.1) are permitted for GGUF downloads."
            return null
        }
        val cleanName = name.trim().ifBlank { "Custom GGUF Model" }
        val rawFileName = cleanUrl.substringAfterLast('/').substringBefore('?').ifBlank {
            "${cleanName.lowercase().replace(Regex("[^a-z0-9]+"), "-")}.gguf"
        }
        val fileName = sanitizeFilename(rawFileName).let {
            if (it.endsWith(".gguf", ignoreCase = true)) it else "$it.gguf"
        }
        val id = "custom_${fileName.lowercase()}"
        val existing = catalog().firstOrNull { it.id == id || it.downloadUrl == cleanUrl || it.filename.equals(fileName, ignoreCase = true) }
        if (existing != null) {
            _lastError.value = "A model with this filename or URL is already in the catalog."
            return existing
        }
        val spec = GgufModelSpec(
            id = id,
            name = cleanName,
            repo = "custom/direct-url",
            filename = fileName,
            downloadUrl = cleanUrl,
            sizeMb = sizeMb.coerceAtLeast(100L),
            minFreeRamMb = minRamMb.coerceAtLeast(350L),
            recommendedRamMb = (minRamMb.coerceAtLeast(350L) * 1.4).toLong(),
            capabilityTier = 2,
            description = "Custom direct GGUF download",
            sha256 = expectedSha256.trim().lowercase()
        )
        _customModels.value = _customModels.value + spec
        return spec
    }

    fun evaluateModels(snapshot: DeviceHardwareSnapshot): List<EvaluatedModel> {
        val all = catalog()
        val recommendedId = recommendBestModel(all, snapshot)?.id
        val statusMap = _activeStatuses.value
        val hashMap = _verifiedHashes.value

        return all.map { spec ->
            val fitPair = evaluateFit(spec, snapshot)
            val finalFile = resolveSafeModelFile(spec.filename)
            val partFile = resolveSafeModelFile("${spec.filename}.part")
            val existsFinal = finalFile.exists() && finalFile.length() > 0L
            val partLen = if (partFile.exists()) partFile.length() else 0L
            val active = statusMap[spec.id]
            val verification = hashMap[spec.id]

            val status = when {
                active != null -> active.first
                existsFinal -> DownloadStatus.COMPLETED
                partLen > 0L -> DownloadStatus.PAUSED
                else -> DownloadStatus.NOT_DOWNLOADED
            }
            val pct = when {
                active != null -> active.second
                existsFinal -> 100
                partLen > 0L && spec.sizeMb > 0L ->
                    ((partLen * 100L) / (spec.sizeMb * 1024L * 1024L)).toInt().coerceIn(1, 99)
                else -> 0
            }

            EvaluatedModel(
                spec = spec,
                fit = fitPair.first,
                fitReason = fitPair.second,
                isRecommended = spec.id == recommendedId,
                installedFile = if (existsFinal) finalFile else null,
                installedBytes = if (existsFinal) finalFile.length() else 0L,
                partialBytes = partLen,
                downloadStatus = status,
                progressPercent = pct,
                verifiedSha256 = verification?.sha256,
                shaStatus = verification?.status
            )
        }
    }

    fun isDownloadActive(modelId: String): Boolean = activeJobs[modelId]?.isActive == true

    fun registerJob(modelId: String, job: Job) {
        activeJobs[modelId] = job
        job.invokeOnCompletion { activeJobs.remove(modelId, job) }
    }

    suspend fun downloadModel(spec: GgufModelSpec) = withContext(Dispatchers.IO) {
        _lastError.value = null
        if (!isAllowedDownloadUrl(spec.downloadUrl)) {
            _lastError.value = "Blocked insecure download URL: ${spec.downloadUrl}"
            return@withContext
        }
        val finalFile = resolveSafeModelFile(spec.filename)
        if (finalFile.exists() && finalFile.length() > 0L) {
            _activeStatuses.value = _activeStatuses.value + (spec.id to (DownloadStatus.COMPLETED to 100))
            return@withContext
        }

        val currentStatus = _activeStatuses.value[spec.id]?.first
        if (currentStatus == DownloadStatus.DOWNLOADING && isDownloadActive(spec.id)) {
            return@withContext
        }

        val partFile = resolveSafeModelFile("${spec.filename}.part")
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        val initialPct = if (existingBytes > 0L && spec.sizeMb > 0L) {
            ((existingBytes * 100L) / (spec.sizeMb * 1024L * 1024L)).toInt().coerceIn(0, 99)
        } else 0

        canceledIds.remove(spec.id)
        _activeStatuses.value = _activeStatuses.value + (spec.id to (DownloadStatus.DOWNLOADING to initialPct))
        var call: Call? = null
        try {
            val reqBuilder = Request.Builder().url(spec.downloadUrl)
            if (existingBytes > 0L) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }
            call = downloadClient.newCall(reqBuilder.build())
            activeCalls[spec.id] = call
            call.execute().use { resp ->
                if (resp.code == 416) {
                    partFile.delete()
                    _activeStatuses.value = _activeStatuses.value + (spec.id to (DownloadStatus.FAILED to 0))
                    _lastError.value = "Stale partial file cleared (HTTP 416). Tap Download to restart."
                    return@withContext
                }
                if (!resp.isSuccessful && resp.code != 206) {
                    _activeStatuses.value = _activeStatuses.value + (spec.id to (DownloadStatus.FAILED to 0))
                    _lastError.value = "Download failed (HTTP ${resp.code}) for ${spec.name}"
                    return@withContext
                }
                val body = resp.body ?: run {
                    _activeStatuses.value = _activeStatuses.value + (spec.id to (DownloadStatus.FAILED to 0))
                    _lastError.value = "Empty response body from ${spec.downloadUrl}"
                    return@withContext
                }
                val isResume = resp.code == 206 && existingBytes > 0L
                val contentLength = body.contentLength()
                val hasExactLength = contentLength > 0L
                val totalExpected = if (isResume) {
                    existingBytes + contentLength.coerceAtLeast(0L)
                } else {
                    contentLength.takeIf { it > 0L } ?: (spec.sizeMb * 1024L * 1024L)
                }

                var downloaded = if (isResume) existingBytes else 0L
                var lastEmittedPct = initialPct
                var lastEmitTimeMs = System.currentTimeMillis()

                FileOutputStream(partFile, isResume).use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            out.write(buffer, 0, read)
                            downloaded += read
                            val pct = if (totalExpected > 0L) {
                                ((downloaded * 100L) / totalExpected).toInt().coerceIn(0, 99)
                            } else 0
                            val now = System.currentTimeMillis()
                            if (pct != lastEmittedPct && (now - lastEmitTimeMs >= 150L || pct == 99)) {
                                lastEmittedPct = pct
                                lastEmitTimeMs = now
                                _activeStatuses.value = _activeStatuses.value + (spec.id to (DownloadStatus.DOWNLOADING to pct))
                            }
                        }
                    }
                }

                // Verify partial file BEFORE promoting/registering it as the final .gguf file.
                if (!partFile.exists() || partFile.length() == 0L) {
                    partFile.delete()
                    _activeStatuses.value = _activeStatuses.value + (spec.id to (DownloadStatus.FAILED to 0))
                    _lastError.value = "Downloaded file for ${spec.name} was empty and not registered."
                    return@withContext
                }
                if (hasExactLength && partFile.length() != totalExpected) {
                    val pct = if (totalExpected > 0L) {
                        ((partFile.length() * 100L) / totalExpected).toInt().coerceIn(0, 99)
                    } else 0
                    _activeStatuses.value = _activeStatuses.value + (spec.id to (DownloadStatus.PAUSED to pct))
                    _lastError.value = "Incomplete download for ${spec.name} (${partFile.length()} / $totalExpected bytes). Tap Resume to continue."
                    return@withContext
                }
                val verification = buildVerification(spec, computeSha256(partFile))
                _verifiedHashes.value = _verifiedHashes.value + (spec.id to verification)
                if (verification.status == ShaStatus.MISMATCH) {
                    partFile.delete()
                    _activeStatuses.value = _activeStatuses.value + (spec.id to (DownloadStatus.FAILED to 0))
                    _lastError.value = "SHA-256 mismatch for ${spec.name}; partial file discarded and not registered."
                    return@withContext
                }

                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                _activeStatuses.value = _activeStatuses.value + (spec.id to (DownloadStatus.COMPLETED to 100))
            }
        } catch (e: CancellationException) {
            markPausedIfPartial(spec, partFile)
            throw e
        } catch (e: IOException) {
            if (call?.isCanceled() == true) {
                markPausedIfPartial(spec, partFile)
            } else {
                _activeStatuses.value = _activeStatuses.value + (spec.id to (DownloadStatus.FAILED to 0))
                _lastError.value = e.localizedMessage ?: "Download I/O error"
            }
        } catch (e: Exception) {
            _activeStatuses.value = _activeStatuses.value + (spec.id to (DownloadStatus.FAILED to 0))
            _lastError.value = e.localizedMessage ?: "Download error"
        } finally {
            activeCalls.remove(spec.id)
            activeJobs.remove(spec.id)
            if (canceledIds.remove(spec.id)) {
                runCatching { partFile.delete() }
                _activeStatuses.value = _activeStatuses.value - spec.id
            }
        }
    }

    private fun markPausedIfPartial(spec: GgufModelSpec, partFile: File) {
        if (canceledIds.contains(spec.id) || !partFile.exists() || partFile.length() == 0L) {
            _activeStatuses.value = _activeStatuses.value - spec.id
            return
        }
        val pct = if (spec.sizeMb > 0L) {
            ((partFile.length() * 100L) / (spec.sizeMb * 1024L * 1024L)).toInt().coerceIn(0, 99)
        } else 0
        _activeStatuses.value = _activeStatuses.value + (spec.id to (DownloadStatus.PAUSED to pct))
    }

    fun pauseDownload(modelId: String) {
        activeCalls.remove(modelId)?.cancel()
        activeJobs.remove(modelId)?.cancel()
    }

    fun cancelAndRemoveDownload(spec: GgufModelSpec) {
        canceledIds.add(spec.id)
        activeCalls.remove(spec.id)?.cancel()
        activeJobs.remove(spec.id)?.cancel()
        runCatching { resolveSafeModelFile("${spec.filename}.part").delete() }
        runCatching { resolveSafeModelFile(spec.filename).delete() }
        _activeStatuses.value = _activeStatuses.value - spec.id
        _verifiedHashes.value = _verifiedHashes.value - spec.id
    }

    suspend fun verifySha256(spec: GgufModelSpec): ShaVerification? = withContext(Dispatchers.IO) {
        val file = resolveSafeModelFile(spec.filename)
        if (!file.exists()) return@withContext null
        val verification = buildVerification(spec, computeSha256(file))
        _verifiedHashes.value = _verifiedHashes.value + (spec.id to verification)
        if (verification.status == ShaStatus.MISMATCH) {
            _lastError.value = "SHA-256 mismatch for ${spec.name}."
        }
        verification
    }

    fun buildTermuxLaunchCommand(spec: GgufModelSpec, port: Int = 8080): String {
        val path = resolveSafeModelFile(spec.filename).absolutePath
        return "llama-server -m \"$path\" --host 127.0.0.1 --port $port -c 2048 -t 4"
    }

    suspend fun checkLlamaServerHealth(endpointUrl: String): LlamaServerStatus = withContext(Dispatchers.IO) {
        val base = endpointUrl.trimEnd('/')
        val healthUrl = "$base/health"
        try {
            val req = Request.Builder().url(healthUrl).get().build()
            healthClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    LlamaServerStatus(
                        running = true,
                        endpoint = base,
                        message = "llama-server is live and healthy (HTTP ${resp.code})."
                    )
                } else {
                    LlamaServerStatus(
                        running = false,
                        endpoint = base,
                        message = "llama-server responded HTTP ${resp.code} at $healthUrl."
                    )
                }
            }
        } catch (e: Exception) {
            LlamaServerStatus(
                running = false,
                endpoint = base,
                message = "llama-server not reachable at $healthUrl (${e.javaClass.simpleName}: ${e.localizedMessage ?: "connection refused"})."
            )
        }
    }

    private fun buildVerification(spec: GgufModelSpec, actualSha: String): ShaVerification {
        val expected = spec.sha256.trim().lowercase()
        val status = when {
            expected.isBlank() -> ShaStatus.COMPUTED
            expected == actualSha.lowercase() -> ShaStatus.VERIFIED
            else -> ShaStatus.MISMATCH
        }
        return ShaVerification(actualSha, status)
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        val DEFAULT_CATALOG = listOf(
            GgufModelSpec(
                id = "qwen2.5-0.5b-instruct-q4",
                name = "Qwen 2.5 0.5B Instruct (Q4_K_M)",
                repo = "Qwen/Qwen2.5-0.5B-Instruct-GGUF",
                filename = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
                downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
                sizeMb = 398L,
                minFreeRamMb = 620L,
                recommendedRamMb = 850L,
                capabilityTier = 3,
                description = "Best accuracy-to-RAM balance for 2 GB RAM ARM64 phones and tablets."
            ),
            GgufModelSpec(
                id = "smollm2-360m-instruct-q8",
                name = "SmolLM2 360M Instruct (Q8_0)",
                repo = "bartowski/SmolLM2-360M-Instruct-GGUF",
                filename = "SmolLM2-360M-Instruct-Q8_0.gguf",
                downloadUrl = "https://huggingface.co/bartowski/SmolLM2-360M-Instruct-GGUF/resolve/main/SmolLM2-360M-Instruct-Q8_0.gguf",
                sizeMb = 386L,
                minFreeRamMb = 550L,
                recommendedRamMb = 760L,
                capabilityTier = 2,
                description = "Ultra-lightweight fast local chat & tool-routing on low-end ARM64."
            ),
            GgufModelSpec(
                id = "tinyllama-1.1b-chat-q4",
                name = "TinyLlama 1.1B Chat (Q4_K_M)",
                repo = "TheBloke/TinyLlama-1.1B-Chat-v1.0-GGUF",
                filename = "tinyllama-1.1b-chat-v1.0.Q4_K_M.gguf",
                downloadUrl = "https://huggingface.co/TheBloke/TinyLlama-1.1B-Chat-v1.0-GGUF/resolve/main/tinyllama-1.1b-chat-v1.0.Q4_K_M.gguf",
                sizeMb = 669L,
                minFreeRamMb = 960L,
                recommendedRamMb = 1350L,
                capabilityTier = 4,
                description = "Tight fit on 2 GB RAM; close background apps before running."
            ),
            GgufModelSpec(
                id = "qwen2.5-1.5b-instruct-q4",
                name = "Qwen 2.5 1.5B Instruct (Q4_K_M)",
                repo = "Qwen/Qwen2.5-1.5B-Instruct-GGUF",
                filename = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
                downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
                sizeMb = 1120L,
                minFreeRamMb = 1500L,
                recommendedRamMb = 2100L,
                capabilityTier = 5,
                description = "High quality local reasoning; requires 3+ GB total RAM devices."
            ),
            GgufModelSpec(
                id = "phi-3-mini-4k-q4",
                name = "Phi-3 Mini 3.8B 4K (Q4_K_M)",
                repo = "microsoft/Phi-3-mini-4k-instruct-gguf",
                filename = "Phi-3-mini-4k-instruct-q4.gguf",
                downloadUrl = "https://huggingface.co/microsoft/Phi-3-mini-4k-instruct-gguf/resolve/main/Phi-3-mini-4k-instruct-q4.gguf",
                sizeMb = 2390L,
                minFreeRamMb = 3000L,
                recommendedRamMb = 4096L,
                capabilityTier = 6,
                description = "Desktop/flagship tablet model (4+ GB RAM required)."
            )
        )

        fun sanitizeFilename(raw: String): String {
            val base = raw.substringAfterLast('/').substringAfterLast('\\')
            val cleaned = base.replace(Regex("[^a-zA-Z0-9._-]+"), "_")
                .replace(Regex("\\.{2,}"), ".")
                .trim('.')
            return cleaned.ifBlank { "model.gguf" }
        }

        fun isAllowedDownloadUrl(url: String): Boolean {
            return runCatching {
                val uri = URI(url)
                val scheme = uri.scheme?.lowercase() ?: return false
                val host = uri.host?.lowercase() ?: return false
                when (scheme) {
                    "https" -> host.isNotBlank()
                    "http" -> host == "127.0.0.1" || host == "localhost"
                    else -> false
                }
            }.getOrDefault(false)
        }

        fun evaluateFit(spec: GgufModelSpec, snapshot: DeviceHardwareSnapshot): Pair<ModelFit, String> {
            val storageNeedMb = spec.sizeMb + 150L
            if (snapshot.freeStorageMb < storageNeedMb) {
                return ModelFit.INCOMPATIBLE to "Needs ${storageNeedMb} MB storage (${snapshot.freeStorageMb} MB free)"
            }
            if (snapshot.availableRamMb < spec.minFreeRamMb || snapshot.totalRamMb < spec.minFreeRamMb) {
                return ModelFit.INCOMPATIBLE to "Needs ${spec.minFreeRamMb} MB free RAM (${snapshot.availableRamMb} MB avail)"
            }
            if (snapshot.availableRamMb < spec.recommendedRamMb) {
                return ModelFit.TIGHT to "Runs with tight headroom (${snapshot.availableRamMb} MB avail / ${spec.recommendedRamMb} MB ideal)"
            }
            return ModelFit.SMOOTH to "Fits comfortably (${snapshot.availableRamMb} MB avail >= ${spec.recommendedRamMb} MB ideal)"
        }

        fun recommendBestModel(
            models: List<GgufModelSpec>,
            snapshot: DeviceHardwareSnapshot
        ): GgufModelSpec? {
            val smooth = models.filter { evaluateFit(it, snapshot).first == ModelFit.SMOOTH }
            if (smooth.isNotEmpty()) {
                return smooth.maxByOrNull { it.capabilityTier }
            }
            val tight = models.filter { evaluateFit(it, snapshot).first == ModelFit.TIGHT }
            return tight.maxByOrNull { it.capabilityTier }
        }
    }
}
