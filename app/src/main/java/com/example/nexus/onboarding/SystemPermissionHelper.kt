package com.example.nexus.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.nexus.models.TermuxBridge

object SystemPermissionHelper {

    fun isNotificationsGranted(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }
                .getOrDefault(true)
        }
    }

    fun isAccessibilityEnabledForApp(context: Context): Boolean {
        return runCatching {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            enabled.split(':')
                .any { entry ->
                    entry.startsWith("${context.packageName}/") || entry.contains(context.packageName)
                }
        }.getOrDefault(false)
    }

    fun isOverlayGranted(context: Context): Boolean {
        return runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        }.getOrDefault(false)
    }

    fun inspectAll(
        context: Context,
        workspaceSafLinked: Boolean,
        workspaceFolderLabel: String
    ): SystemPermissionSnapshot {
        val termuxInstalled = TermuxBridge.isTermuxInstalled(context)
        val termuxGranted = termuxInstalled && TermuxBridge.hasRunCommandPermission(context)
        return SystemPermissionSnapshot(
            notificationsGranted = isNotificationsGranted(context),
            notificationsRequiresRuntime = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            workspaceSafLinked = workspaceSafLinked,
            workspaceFolderLabel = workspaceFolderLabel,
            termuxInstalled = termuxInstalled,
            termuxRunCommandGranted = termuxGranted,
            accessibilityEnabled = isAccessibilityEnabledForApp(context),
            overlayGranted = isOverlayGranted(context),
            batteryOptimizationIgnored = isIgnoringBatteryOptimizations(context),
            apiLevel = Build.VERSION.SDK_INT
        )
    }

    /**
     * Play-Policy-compliant query for launchable apps using `<queries>` MAIN/LAUNCHER
     * instead of `QUERY_ALL_PACKAGES`.
     */
    fun listLaunchableApps(context: Context): List<LaunchableAppInfo> {
        return runCatching {
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
            resolved
                .mapNotNull { ri ->
                    val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg == context.packageName) return@mapNotNull null
                    val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
                    LaunchableAppInfo(packageName = pkg, label = label.ifBlank { pkg })
                }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }
        }.getOrDefault(emptyList())
    }

    fun buildAccessibilitySettingsIntent(): Intent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    fun buildAppInfoIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
        }

    fun buildOverlaySettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
            data = Uri.parse("package:${context.packageName}")
        }

    fun buildBatteryOptimizationSettingsIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

    fun buildNotificationSettingsIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
        } else {
            buildAppInfoIntent(context)
        }

    fun safeLaunchIntent(context: Context, primary: Intent, fallback: Intent? = null): Boolean {
        val launchedPrimary = runCatching {
            primary.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(primary)
            true
        }.getOrDefault(false)
        if (launchedPrimary) return true
        if (fallback != null) {
            return runCatching {
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(fallback)
                true
            }.getOrDefault(false)
        }
        return false
    }
}
