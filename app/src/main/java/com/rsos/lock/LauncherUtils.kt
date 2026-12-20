package com.rsos.lock

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

object LauncherUtils {

    fun getInstalledLaunchers(context: Context): List<LauncherAppInfo> {
        val pm = context.packageManager
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
        }

        val resolveInfos = pm.queryIntentActivities(homeIntent, PackageManager.MATCH_ALL)
        val selfPackage = context.packageName
        val seenPackages = HashSet<String>()
        val launchers = mutableListOf<LauncherAppInfo>()

        for (info in resolveInfos) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == selfPackage || !seenPackages.add(pkg)) continue

            val label = info.loadLabel(pm)?.toString().orEmpty().ifBlank { pkg }
            val icon = try {
                info.loadIcon(pm)
            } catch (_: Exception) {
                null
            }
            launchers.add(LauncherAppInfo(label = label, packageName = pkg, icon = icon))
        }

        return launchers.sortedBy { it.label.lowercase() }
    }

    fun getInstalledLaunchableApps(context: Context): List<LauncherAppInfo> {
        val pm = context.packageManager
        val launchIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }

        val resolveInfos = pm.queryIntentActivities(launchIntent, PackageManager.MATCH_ALL)
        val selfPackage = context.packageName
        val seenPackages = HashSet<String>()
        val apps = mutableListOf<LauncherAppInfo>()

        for (info in resolveInfos) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == selfPackage || !seenPackages.add(pkg)) continue

            val label = info.loadLabel(pm)?.toString().orEmpty().ifBlank { pkg }
            val icon = try {
                info.loadIcon(pm)
            } catch (_: Exception) {
                null
            }
            apps.add(LauncherAppInfo(label = label, packageName = pkg, icon = icon))
        }

        return apps.sortedBy { it.label.lowercase() }
    }

    fun launchAppByPackage(context: Context, packageName: String): Boolean {
        if (packageName.isBlank() || !isPackageInstalled(context, packageName)) return false
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } ?: return false

        return try {
            context.startActivity(launchIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun isPackageInstalled(context: Context, packageName: String): Boolean {
        return try {
            context.packageManager.getApplicationInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun launchTargetLauncher(context: Context, packageName: String): Boolean {
        if (!isPackageInstalled(context, packageName)) return false

        val pm = context.packageManager
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }

        val resolvedHome = pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        val launchIntent = if (resolvedHome != null) {
            homeIntent
        } else {
            pm.getLaunchIntentForPackage(packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
        } ?: return false

        return try {
            context.startActivity(launchIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun openOverlayPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            openAppSettingsFallback(context)
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun requestIgnoreBatteryOptimizations(context: Context) {
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
                openAppSettingsFallback(context)
            }
        }
    }

    private fun openAppSettingsFallback(context: Context) {
        try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }
}
