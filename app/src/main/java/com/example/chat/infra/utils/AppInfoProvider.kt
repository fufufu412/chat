package com.example.chat.infra.utils

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager

/**
 * 应用信息提供者（纯工具类，不注册为 LLM Tool）。
 *
 * 从旧 AppTool 中提取的非 LLM 方法，供 settings UI 及内部模块使用。
 */
object AppInfoProvider {

    fun getAppName(context: Context, packageName: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    } catch (_: Exception) { packageName }

    fun getCurrentPackageName(context: Context): String = context.packageName

    fun getVersionName(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "Unknown"
    } catch (_: Exception) { "Unknown" }

    fun getVersionCode(context: Context): Long = try {
        val pi = context.packageManager.getPackageInfo(context.packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) pi.longVersionCode
        else @Suppress("DEPRECATION") pi.versionCode.toLong()
    } catch (_: Exception) { 0L }

    fun isSystemApp(context: Context, packageName: String): Boolean = try {
        val ai = context.packageManager.getApplicationInfo(packageName, 0)
        (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
    } catch (_: Exception) { false }

    fun isAppInstalled(context: Context, packageName: String): Boolean = try {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) { false }

    fun getInstalledApps(context: Context, systemApps: Boolean = true): List<Map<String, Any>> {
        val pm = context.packageManager
        return pm.getInstalledPackages(0).mapNotNull { pi ->
            try {
                val name = pm.getApplicationLabel(pm.getApplicationInfo(pi.packageName, 0)).toString()
                val isSys = (pi.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0
                if (!systemApps && isSys) return@mapNotNull null
                mapOf("packageName" to pi.packageName, "appName" to name, "versionName" to (pi.versionName ?: ""), "isSystemApp" to isSys)
            } catch (_: Exception) { null }
        }
    }
}
