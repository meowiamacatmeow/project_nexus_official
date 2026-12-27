package com.example.nexus.device

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class MemInfoStats(
    val totalMb: Long,
    val availableMb: Long,
    val freeMb: Long
)

data class RuntimeProbe(
    val name: String,
    val installed: Boolean,
    val detail: String
)

data class DeviceHardwareSnapshot(
    val deviceName: String,
    val androidVersion: String,
    val abi: String,
    val cpuCores: Int,
    val cpuModel: String,
    val totalRamMb: Long,
    val availableRamMb: Long,
    val freeStorageMb: Long,
    val totalStorageMb: Long,
    val sourceTag: String, // "DETECTED"
    val runtimes: List<RuntimeProbe>,
    val scannedAt: Long = System.currentTimeMillis()
) {
    val tierLabel: String
        get() = when {
            totalRamMb <= 2300L -> "Low-RAM Tier (≤2 GB)"
            totalRamMb <= 4300L -> "Entry / Mid Tier (3–4 GB)"
            totalRamMb <= 6500L -> "Mid Tier (5–6 GB)"
            else -> "High-RAM Tier (8+ GB)"
        }
}

class DeviceAdapter(private val context: Context) {
    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .build()

    fun scan(
        llamaServerUrl: String = "http://127.0.0.1:8080"
    ): DeviceHardwareSnapshot {
        val runtimes = detectRuntimes(llamaServerUrl)
        val mem = readMemoryStats()
        val statFs = StatFs(context.filesDir.absolutePath)
        val freeStorageMb = statFs.availableBytes / (1024L * 1024L)
        val totalStorageMb = statFs.totalBytes / (1024L * 1024L)
        val cpuInfo = readCpuModel()

        return DeviceHardwareSnapshot(
            deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}",
            androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
            cpuCores = Runtime.getRuntime().availableProcessors(),
            cpuModel = cpuInfo,
            totalRamMb = mem.totalMb,
            availableRamMb = mem.availableMb,
            freeStorageMb = freeStorageMb,
            totalStorageMb = totalStorageMb,
            sourceTag = "DETECTED",
            runtimes = runtimes
        )
    }

    private fun readMemoryStats(): MemInfoStats {
        val procFile = File("/proc/meminfo")
        if (procFile.canRead()) {
            val parsed = runCatching { parseProcMemInfo(procFile.readText()) }.getOrNull()
            if (parsed != null && parsed.totalMb > 0) {
                return parsed
            }
        }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        if (am != null) {
            am.getMemoryInfo(mi)
            val totalMb = mi.totalMem / (1024L * 1024L)
            val availMb = mi.availMem / (1024L * 1024L)
            return MemInfoStats(totalMb = totalMb, availableMb = availMb, freeMb = availMb)
        }
        return MemInfoStats(totalMb = 2048L, availableMb = 1024L, freeMb = 1024L)
    }

    private fun readCpuModel(): String {
        val cpuFile = File("/proc/cpuinfo")
        if (cpuFile.canRead()) {
            runCatching {
                cpuFile.useLines { lines ->
                    for (line in lines) {
                        if (line.startsWith("Hardware", ignoreCase = true) ||
                            line.startsWith("model name", ignoreCase = true)
                        ) {
                            val value = line.substringAfter(":").trim()
                            if (value.isNotBlank()) return value
                        }
                    }
                }
            }
        }
        return Build.HARDWARE ?: "ARM/Android SoC"
    }

    fun detectRuntimes(llamaServerUrl: String): List<RuntimeProbe> {
        val llamaHealthy = probeLlamaHealth(llamaServerUrl)
        val pathDirs = System.getenv("PATH")?.split(":")?.map { File(it) }.orEmpty()
        fun findBinary(name: String): String? {
            val extraDirs = listOf(
                File("/data/data/com.termux/files/usr/bin"),
                File("/system/bin"),
                File("/vendor/bin")
            )
            return (pathDirs + extraDirs).firstOrNull { dir ->
                val f = File(dir, name)
                f.exists() && f.canExecute()
            }?.absolutePath
        }

        val llamaBin = findBinary("llama-server")
        val llamaCli = findBinary("llama-cli")
        val nodeBin = findBinary("node")
        val pyBin = findBinary("python3")
        val ollamaBin = findBinary("ollama")

        return listOf(
            RuntimeProbe(
                name = "llama-server (HTTP)",
                installed = llamaHealthy || llamaBin != null,
                detail = when {
                    llamaHealthy -> "Healthy at $llamaServerUrl/health"
                    llamaBin != null -> "Binary found at $llamaBin (not running)"
                    else -> "Not detected on device"
                }
            ),
            RuntimeProbe(
                name = "llama-cli",
                installed = llamaCli != null,
                detail = llamaCli?.let { "Found at $it" } ?: "Not installed"
            ),
            RuntimeProbe(
                name = "ollama",
                installed = ollamaBin != null,
                detail = ollamaBin?.let { "Found at $it" } ?: "Not installed"
            ),
            RuntimeProbe(
                name = "node",
                installed = nodeBin != null,
                detail = nodeBin?.let { "Found at $it" } ?: "Not installed (Android JVM sandbox active)"
            ),
            RuntimeProbe(
                name = "python3",
                installed = pyBin != null,
                detail = pyBin?.let { "Found at $it" } ?: "Not installed"
            )
        )
    }

    fun probeLlamaHealth(llamaServerUrl: String): Boolean {
        val url = "${llamaServerUrl.trimEnd('/')}/health"
        return runCatching {
            val req = Request.Builder().url(url).get().build()
            probeClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    companion object {
        fun parseProcMemInfo(raw: String): MemInfoStats {
            var totalKb = 0L
            var availKb = 0L
            var freeKb = 0L
            raw.lineSequence().forEach { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 2) {
                    val valueKb = parts[1].toLongOrNull() ?: 0L
                    when {
                        line.startsWith("MemTotal:") -> totalKb = valueKb
                        line.startsWith("MemAvailable:") -> availKb = valueKb
                        line.startsWith("MemFree:") -> freeKb = valueKb
                    }
                }
            }
            val effectiveAvail = if (availKb > 0L) availKb else freeKb
            return MemInfoStats(
                totalMb = totalKb / 1024L,
                availableMb = effectiveAvail / 1024L,
                freeMb = freeKb / 1024L
            )
        }
    }
}
