package com.example.nexus.terminal

import android.os.StatFs
import com.example.nexus.ai.AiProviderLayer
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class ProotEnvState {
    NOT_INSTALLED,
    DOWNLOADING,
    PAUSED,
    VERIFYING,
    ARCHIVE_VERIFIED,
    EXTRACTED_READY,
    SHA_MISMATCH,
    FAILED
}

data class ProotRootfsSpec(
    val id: String = "alpine-minirootfs-3.20-arm64",
    val name: String = "Alpine Linux 3.20 Minirootfs (arm64)",
    val filename: String = "alpine-minirootfs-3.20.3-aarch64.tar.gz",
    val downloadUrl: String = "https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/aarch64/alpine-minirootfs-3.20.3-aarch64.tar.gz",
    val estimatedSizeMb: Long = 4L,
    val minFreeStorageMb: Long = 250L,
    val expectedSha256: String = ""
)

data class ProotEnvironmentSnapshot(
    val spec: ProotRootfsSpec = ProotRootfsSpec(),
    val state: ProotEnvState = ProotEnvState.NOT_INSTALLED,
    val progressPercent: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val freeStorageMb: Long = 0L,
    val verifiedSha256: String? = null,
    val arm64Supported: Boolean = false,
    val prootBinaryBundled: Boolean = false,
    val prootBinaryPath: String = "",
    val sharedWorkspacePath: String = "",
    val errorMessage: String? = null
)

/**
 * Manages the optional Inbuilt Linux (`proot`) environment files, resumable HTTP Range rootfs
 * download, SHA-256 verification, workspace-only bind mount args, and cleanup.
 *
 * NOTE: This build does NOT bundle an `arm64-v8a/libproot.so` ELF binary in `jniLibs/`, and
 * does not extract tar.gz archives automatically or download executable binaries at runtime
 * (Google Play Policy prohibits Dynamic Code Loading). All status checks report honestly.
 */
class ProotEnvironmentManager(
    val envDir: File,
    private val nativeLibDir: File,
    private val supportedAbis: List<String>,
    private val freeStorageProvider: () -> Long = { computeFreeStorageMb(envDir) }
) {
    init {
        if (!envDir.exists()) envDir.mkdirs()
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val archiveDir = File(envDir, "archives")
    val rootfsDir = File(envDir, "rootfs")

    private var activeJob: Job? = null
    private var activeCall: Call? = null
    private val canceledFlag = AtomicBoolean(false)

    private val _snapshot = MutableStateFlow(buildInitialSnapshot(ProotRootfsSpec()))
    val snapshot: StateFlow<ProotEnvironmentSnapshot> = _snapshot.asStateFlow()

    val prootBinaryFile: File
        get() = File(nativeLibDir, "libproot.so")

    fun isArm64Supported(): Boolean =
        supportedAbis.any { it.equals("arm64-v8a", ignoreCase = true) }

    fun isProotBinaryBundled(): Boolean =
        prootBinaryFile.let { it.exists() && it.isFile && it.canExecute() }

    fun isRootfsExtracted(): Boolean =
        File(rootfsDir, "bin/sh").exists() || File(rootfsDir, "usr/bin/sh").exists()

    fun archiveFile(spec: ProotRootfsSpec = _snapshot.value.spec): File =
        File(archiveDir, spec.filename)

    fun partialFile(spec: ProotRootfsSpec = _snapshot.value.spec): File =
        File(archiveDir, "${spec.filename}.part")

    fun refreshSnapshot(sharedWorkspacePath: String = _snapshot.value.sharedWorkspacePath) {
        val current = _snapshot.value
        val archive = archiveFile(current.spec)
        val part = partialFile(current.spec)
        val nextState = when {
            current.state == ProotEnvState.DOWNLOADING || current.state == ProotEnvState.VERIFYING -> current.state
            isRootfsExtracted() -> ProotEnvState.EXTRACTED_READY
            archive.exists() && archive.length() > 0L -> current.state.takeIf {
                it == ProotEnvState.ARCHIVE_VERIFIED || it == ProotEnvState.SHA_MISMATCH
            } ?: ProotEnvState.ARCHIVE_VERIFIED
            part.exists() && part.length() > 0L -> ProotEnvState.PAUSED
            else -> ProotEnvState.NOT_INSTALLED
        }
        val bytes = when {
            archive.exists() -> archive.length()
            part.exists() -> part.length()
            else -> 0L
        }
        val total = current.totalBytes.takeIf { it > 0L } ?: (current.spec.estimatedSizeMb * 1024L * 1024L)
        val pct = if (total > 0L) ((bytes * 100L) / total).toInt().coerceIn(0, 100) else 0
        _snapshot.value = current.copy(
            state = nextState,
            downloadedBytes = bytes,
            progressPercent = if (nextState == ProotEnvState.ARCHIVE_VERIFIED || nextState == ProotEnvState.EXTRACTED_READY) 100 else pct,
            freeStorageMb = freeStorageProvider(),
            arm64Supported = isArm64Supported(),
            prootBinaryBundled = isProotBinaryBundled(),
            prootBinaryPath = prootBinaryFile.absolutePath,
            sharedWorkspacePath = sharedWorkspacePath
        )
    }

    fun updateSpec(customUrl: String, expectedSha256: String = "") {
        val cleanUrl = customUrl.trim()
        if (cleanUrl.isBlank()) return
        if (AiProviderLayer.isNonLoopbackCleartext(cleanUrl)) {
            _snapshot.value = _snapshot.value.copy(
                errorMessage = "Only HTTPS URLs (or loopback http://127.0.0.1) are allowed for rootfs downloads."
            )
            return
        }
        val uri = runCatching { URI(cleanUrl) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") {
            _snapshot.value = _snapshot.value.copy(errorMessage = "Invalid rootfs URL scheme.")
            return
        }
        val filename = uri.path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "nexus-rootfs-arm64.tar.gz"
        val cleanSha = expectedSha256.trim().lowercase()
        val nextSpec = ProotRootfsSpec(
            id = "custom-${filename.hashCode()}",
            name = "Custom Rootfs ($filename)",
            filename = filename.replace(Regex("[^a-zA-Z0-9._-]"), "_"),
            downloadUrl = cleanUrl,
            estimatedSizeMb = 4L,
            minFreeStorageMb = 250L,
            expectedSha256 = cleanSha
        )
        _snapshot.value = buildInitialSnapshot(nextSpec, _snapshot.value.sharedWorkspacePath)
    }

    fun registerJob(job: Job) {
        activeJob = job
    }

    fun isDownloading(): Boolean = activeJob?.isActive == true

    suspend fun downloadRootfs() = withContext(Dispatchers.IO) {
        val spec = _snapshot.value.spec
        canceledFlag.set(false)
        if (AiProviderLayer.isNonLoopbackCleartext(spec.downloadUrl)) {
            _snapshot.value = _snapshot.value.copy(
                state = ProotEnvState.FAILED,
                errorMessage = "Blocked non-loopback cleartext URL. Use HTTPS."
            )
            return@withContext
        }
        val freeMb = freeStorageProvider()
        if (freeMb < spec.minFreeStorageMb) {
            _snapshot.value = _snapshot.value.copy(
                state = ProotEnvState.FAILED,
                freeStorageMb = freeMb,
                errorMessage = "Insufficient free storage (${freeMb} MB free, need >= ${spec.minFreeStorageMb} MB)."
            )
            return@withContext
        }
        if (!archiveDir.exists()) archiveDir.mkdirs()

        val part = partialFile(spec)
        val finalFile = archiveFile(spec)
        var existingBytes = if (part.exists()) part.length() else 0L

        _snapshot.value = _snapshot.value.copy(
            state = ProotEnvState.DOWNLOADING,
            downloadedBytes = existingBytes,
            freeStorageMb = freeMb,
            errorMessage = null
        )

        try {
            val reqBuilder = Request.Builder().url(spec.downloadUrl)
            if (existingBytes > 0L) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }
            val call = client.newCall(reqBuilder.build())
            activeCall = call
            call.execute().use { response ->
                if (response.code == 416) {
                    // Already complete on disk
                } else if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}: ${response.message}")
                } else {
                    val body = response.body ?: throw IOException("Empty download response body.")
                    val append = response.code == 206 && existingBytes > 0L
                    if (!append && existingBytes > 0L) {
                        part.delete()
                        existingBytes = 0L
                    }
                    val contentLength = body.contentLength()
                    val total = if (contentLength > 0L) existingBytes + contentLength else spec.estimatedSizeMb * 1024L * 1024L

                    body.byteStream().use { input ->
                        FileOutputStream(part, append).use { output ->
                            val buf = ByteArray(16 * 1024)
                            var written = existingBytes
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buf)
                                if (read == -1) break
                                output.write(buf, 0, read)
                                written += read
                                val pct = if (total > 0L) ((written * 100L) / total).toInt().coerceIn(0, 99) else 0
                                _snapshot.value = _snapshot.value.copy(
                                    state = ProotEnvState.DOWNLOADING,
                                    downloadedBytes = written,
                                    totalBytes = total,
                                    progressPercent = pct
                                )
                            }
                        }
                    }
                }
            }
            activeCall = null
            if (!part.exists() || part.length() == 0L) {
                throw IOException("Downloaded rootfs archive is empty.")
            }

            _snapshot.value = _snapshot.value.copy(
                state = ProotEnvState.VERIFYING,
                downloadedBytes = part.length(),
                progressPercent = 100
            )
            val computedSha = computeSha256(part)
            val expected = spec.expectedSha256.trim().lowercase()
            if (expected.isNotEmpty() && computedSha != expected) {
                _snapshot.value = _snapshot.value.copy(
                    state = ProotEnvState.SHA_MISMATCH,
                    verifiedSha256 = computedSha,
                    errorMessage = "SHA-256 mismatch. Expected ${expected.take(16)}..., got ${computedSha.take(16)}... Archive NOT registered."
                )
                return@withContext
            }

            if (finalFile.exists()) finalFile.delete()
            if (!part.renameTo(finalFile)) {
                part.copyTo(finalFile, overwrite = true)
                part.delete()
            }
            _snapshot.value = _snapshot.value.copy(
                state = if (isRootfsExtracted()) ProotEnvState.EXTRACTED_READY else ProotEnvState.ARCHIVE_VERIFIED,
                downloadedBytes = finalFile.length(),
                totalBytes = finalFile.length(),
                progressPercent = 100,
                verifiedSha256 = computedSha,
                errorMessage = null
            )
        } catch (e: CancellationException) {
            activeCall = null
            if (canceledFlag.get()) {
                part.delete()
                _snapshot.value = buildInitialSnapshot(spec, _snapshot.value.sharedWorkspacePath)
            } else {
                _snapshot.value = _snapshot.value.copy(
                    state = ProotEnvState.PAUSED,
                    downloadedBytes = if (part.exists()) part.length() else 0L
                )
            }
            throw e
        } catch (e: Exception) {
            activeCall = null
            _snapshot.value = _snapshot.value.copy(
                state = ProotEnvState.FAILED,
                errorMessage = e.localizedMessage ?: "Rootfs download failed."
            )
        }
    }

    fun pauseDownload() {
        canceledFlag.set(false)
        activeCall?.cancel()
        activeJob?.cancel()
        val part = partialFile()
        _snapshot.value = _snapshot.value.copy(
            state = ProotEnvState.PAUSED,
            downloadedBytes = if (part.exists()) part.length() else 0L
        )
    }

    fun cancelDownload() {
        canceledFlag.set(true)
        activeCall?.cancel()
        activeJob?.cancel()
        partialFile().delete()
        _snapshot.value = buildInitialSnapshot(_snapshot.value.spec, _snapshot.value.sharedWorkspacePath)
    }

    suspend fun verifyArchiveSha256(): String? = withContext(Dispatchers.IO) {
        val file = archiveFile()
        if (!file.exists()) return@withContext null
        val sha = computeSha256(file)
        val expected = _snapshot.value.spec.expectedSha256.trim().lowercase()
        val mismatch = expected.isNotEmpty() && sha != expected
        _snapshot.value = _snapshot.value.copy(
            state = if (mismatch) ProotEnvState.SHA_MISMATCH else _snapshot.value.state,
            verifiedSha256 = sha,
            errorMessage = if (mismatch) "SHA-256 mismatch against expected digest." else null
        )
        sha
    }

    suspend fun removeEnvironment() = withContext(Dispatchers.IO) {
        cancelDownload()
        if (archiveDir.exists()) archiveDir.deleteRecursively()
        if (rootfsDir.exists()) rootfsDir.deleteRecursively()
        _snapshot.value = buildInitialSnapshot(_snapshot.value.spec, _snapshot.value.sharedWorkspacePath)
    }

    /**
     * Constructs a confined `proot` invocation mounting ONLY the user-chosen shared workspace
     * directory at `/workspace` (never mounting `/` or broad `/sdcard`).
     */
    fun buildProotArgv(workspaceHostDir: File, command: String): List<String> {
        val cleanWorkspace = workspaceHostDir.canonicalPath
        val cleanRootfs = rootfsDir.canonicalPath
        require(command.isNotBlank() && !command.contains('\u0000')) { "Invalid command." }
        return listOf(
            prootBinaryFile.absolutePath,
            "--link2symlink",
            "-0",
            "-r", cleanRootfs,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "$cleanWorkspace:/workspace",
            "-w", "/workspace",
            "/usr/bin/env", "-i",
            "HOME=/root",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "TERM=xterm-256color",
            "/bin/sh", "-c", command
        )
    }

    private fun buildInitialSnapshot(
        spec: ProotRootfsSpec,
        sharedWorkspacePath: String = ""
    ): ProotEnvironmentSnapshot {
        val archive = archiveFile(spec)
        val part = partialFile(spec)
        val state = when {
            isRootfsExtracted() -> ProotEnvState.EXTRACTED_READY
            archive.exists() && archive.length() > 0L -> ProotEnvState.ARCHIVE_VERIFIED
            part.exists() && part.length() > 0L -> ProotEnvState.PAUSED
            else -> ProotEnvState.NOT_INSTALLED
        }
        val bytes = when {
            archive.exists() -> archive.length()
            part.exists() -> part.length()
            else -> 0L
        }
        return ProotEnvironmentSnapshot(
            spec = spec,
            state = state,
            progressPercent = if (state == ProotEnvState.ARCHIVE_VERIFIED || state == ProotEnvState.EXTRACTED_READY) 100 else 0,
            downloadedBytes = bytes,
            totalBytes = if (archive.exists()) archive.length() else spec.estimatedSizeMb * 1024L * 1024L,
            freeStorageMb = freeStorageProvider(),
            arm64Supported = isArm64Supported(),
            prootBinaryBundled = isProotBinaryBundled(),
            prootBinaryPath = prootBinaryFile.absolutePath,
            sharedWorkspacePath = sharedWorkspacePath
        )
    }

    companion object {
        fun computeSha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun computeFreeStorageMb(dir: File): Long {
            return runCatching {
                val target = if (dir.exists()) dir else dir.parentFile ?: dir
                val stat = StatFs(target.absolutePath)
                (stat.availableBlocksLong * stat.blockSizeLong) / (1024L * 1024L)
            }.getOrDefault(0L)
        }
    }
}
