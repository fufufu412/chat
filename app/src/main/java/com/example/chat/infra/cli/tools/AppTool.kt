package com.example.chat.infra.cli.tools

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.provider.Settings
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.infra.cli.anno.DangerousOp
import com.example.chat.infra.cli.anno.DangerousOperation
import com.example.chat.infra.cli.security.SecurityValidator
import androidx.core.net.toUri
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 应用相关工具类
 * 注意：部分方法被标记为危险操作，需要用户手动授权
 */
@Tool(name = "AppTool", category = "应用管理")
class AppTool(private val context: Context) {

    /**
     * 获取当前应用包名
     */
    fun getCurrentPackageName(): String {
        return context.packageName
    }

    /**
     * 获取当前应用版本名
     */
    fun getCurrentVersionName(): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "Unknown"
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    /**
     * 获取当前应用版本号
     */
    fun getCurrentVersionCode(): Long {
        return try {
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode.toLong()
            }
        } catch (e: Exception) {
            0L
        }
    }

    /**
     * 获取当前应用名称
     */
    fun getCurrentAppName(): String {
        return try {
            val applicationInfo = context.packageManager.getApplicationInfo(context.packageName, 0)
            context.packageManager.getApplicationLabel(applicationInfo).toString()
        } catch (e: Exception) {
            "Unknown"
        }
    }

    /**
     * 获取当前应用图标
     */
    fun getCurrentAppIcon(): Drawable? {
        return try {
            context.packageManager.getApplicationIcon(context.packageName)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 获取指定包名的应用信息
     * 注意：此操作需要用户授权
     */
    @ToolMethod(title = "查询应用信息", description = "查询指定应用的版本号、应用名、是否系统应用等信息")
    @DangerousOp(DangerousOperation.QUERY_APP_INFO)
    fun getAppInfo(@ToolParam("packageName", description = "应用包名") packageName: String): Map<String, Any?> {
        return try {
            val packageInfo = context.packageManager.getPackageInfo(packageName, 0)
            mapOf(
                "packageName" to packageInfo.packageName,
                "versionName" to packageInfo.versionName,
                "versionCode" to if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    packageInfo.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    packageInfo.versionCode.toLong()
                },
                "appName" to try {
                    context.packageManager.getApplicationLabel(
                        context.packageManager.getApplicationInfo(packageName, 0)
                    ).toString()
                } catch (e: Exception) {
                    packageInfo.packageName
                },
                "isSystemApp" to isSystemApp(packageName),
                "isUpdatedSystemApp" to isUpdatedSystemApp(packageName)
            )
        } catch (e: Exception) {
            mapOf("error" to e.message)
        }
    }

    /**
     * 检查指定包名是否为系统应用
     */
    fun isSystemApp(@ToolParam("packageName") packageName: String): Boolean {
        return try {
            val applicationInfo = context.packageManager.getApplicationInfo(packageName, 0)
            (applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 检查指定包名是否为更新后的系统应用
     */
    fun isUpdatedSystemApp(@ToolParam("packageName") packageName: String): Boolean {
        return try {
            val applicationInfo = context.packageManager.getApplicationInfo(packageName, 0)
            (applicationInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 根据应用名搜索包名
     * 从已安装应用中模糊匹配，返回最相关的结果
     */
    @ToolMethod(title = "搜索应用包名", description = "根据应用名称关键词搜索已安装应用的包名，支持模糊匹配")
    fun searchApp(@ToolParam("keyword", description = "应用名称关键词，如\"微信\"、\"wechat\"、\"QQ音乐\"") keyword: String): String {
        if (keyword.isBlank()) return "搜索关键词不能为空"

        val pm = context.packageManager
        val packages = pm.getInstalledPackages(0)
        val lowerKeyword = keyword.lowercase()

        data class MatchResult(val appName: String, val packageName: String, val score: Int)

        val results = packages.mapNotNull { packageInfo ->
            val appName = try {
                pm.getApplicationLabel(pm.getApplicationInfo(packageInfo.packageName, 0)).toString()
            } catch (e: Exception) {
                return@mapNotNull null
            }
            val pkgName = packageInfo.packageName
            val lowerAppName = appName.lowercase()
            val lowerPkgName = pkgName.lowercase()

            // 评分：精确匹配 > 包含匹配 > 包名匹配
            val score = when {
                lowerAppName == lowerKeyword -> 100           // 应用名精确匹配
                lowerAppName.startsWith(lowerKeyword) -> 80   // 应用名前缀匹配
                lowerAppName.contains(lowerKeyword) -> 60     // 应用名包含匹配
                lowerPkgName.contains(lowerKeyword) -> 40     // 包名包含匹配
                // 逐字符匹配（处理"微信"匹配"微信读书"等场景）
                lowerKeyword.all { c -> lowerAppName.contains(c) } && lowerKeyword.length >= 2 -> 20
                else -> 0
            }

            if (score > 0) MatchResult(appName, pkgName, score) else null
        }
            .sortedByDescending { it.score }
            .take(5)

        if (results.isEmpty()) return "未找到与\"$keyword\"匹配的已安装应用"

        val sb = StringBuilder("搜索\"$keyword\"的结果：\n")
        results.forEachIndexed { index, r ->
            sb.append("${index + 1}. ${r.appName} -> ${r.packageName}")
            if (index < results.size - 1) sb.append("\n")
        }
        return sb.toString()
    }

    /**
     * 获取所有已安装应用列表
     * 注意：此操作需要用户授权
     */
    @ToolMethod(title = "获取应用列表", description = "获取设备上所有已安装应用的列表")
    @DangerousOp(DangerousOperation.QUERY_APP_INFO)
    fun getInstalledApps(): List<Map<String, Any>> {
        val packages = context.packageManager.getInstalledPackages(0)
        return packages.mapNotNull { packageInfo ->
            try {
                mapOf(
                    "packageName" to packageInfo.packageName,
                    "versionName" to (packageInfo.versionName ?: "Unknown"),
                    "appName" to try {
                        context.packageManager.getApplicationLabel(
                            context.packageManager.getApplicationInfo(packageInfo.packageName, 0)
                        ).toString()
                    } catch (e: Exception) {
                        packageInfo.packageName
                    },
                    "isSystemApp" to isSystemApp(packageInfo.packageName)
                )
            } catch (e: Exception) {
                null
            }
        }
    }

    /**
     * 获取已安装的非系统应用列表
     */
    fun getUserInstalledApps(): List<Map<String, Any>> {
        return getInstalledApps().filter { !(it["isSystemApp"] as Boolean) }
    }

    /**
     * 检查指定应用是否已安装
     */
    @ToolMethod(title = "检查应用安装", description = "检查指定包名的应用是否已安装")
    fun isAppInstalled(@ToolParam("packageName", description = "应用包名") packageName: String): String {
        return try {
            context.packageManager.getPackageInfo(packageName, 0)
            val appName = try {
                context.packageManager.getApplicationLabel(
                    context.packageManager.getApplicationInfo(packageName, 0)
                ).toString()
            } catch (e: Exception) {
                packageName
            }
            "$appName ($packageName) 已安装"
        } catch (e: PackageManager.NameNotFoundException) {
            "$packageName 未安装"
        }
    }

    /**
     * 启动指定应用
     * 注意：此操作需要用户授权确认
     */
    @ToolMethod(title = "正在启动应用", description = "启动已安装的应用程序")
    @DangerousOp(DangerousOperation.LAUNCH_APP)
    suspend fun launchApp(@ToolParam("packageName", description = "应用包名") packageName: String): String {
        android.util.Log.d("AppTool", "launchApp start: $packageName")

        // 安全验证：检查包名格式
        val validation = SecurityValidator.validatePackageName(packageName)
        if (!validation.isValid) {
            android.util.Log.e("AppTool", "Package name validation failed: ${validation.errorMessage}")
            return "启动失败: 包名格式无效 (${validation.errorMessage})"
        }

        // 安全验证：检查是否是系统应用（静态+动态检查）
        if (SecurityValidator.isForbiddenPackage(context, packageName)) {
            android.util.Log.e("AppTool", "Attempted to launch system package: $packageName")
            return "启动失败: 禁止启动系统应用 $packageName"
        }

        // 获取应用名称用于返回信息
        val appName = try {
            context.packageManager.getApplicationLabel(
                context.packageManager.getApplicationInfo(packageName, 0)
            ).toString()
        } catch (e: Exception) {
            packageName
        }

        return try {
            // 先检查包是否存在
            val packageInfo = try {
                context.packageManager.getPackageInfo(packageName, 0)
            } catch (e: PackageManager.NameNotFoundException) {
                android.util.Log.e("AppTool", "Package not found: $packageName")
                return "启动失败: 应用 $packageName 未安装"
            }
            android.util.Log.d("AppTool", "PackageInfo: ${packageInfo.packageName}, enabled=${packageInfo.applicationInfo?.enabled}")

            // 检查应用是否启用
            if (packageInfo.applicationInfo?.enabled == false) {
                android.util.Log.w("AppTool", "App is disabled: $packageName")
                return "启动失败: 应用 $appName ($packageName) 已被禁用"
            }

            // 方法1: getLaunchIntentForPackage
            var intent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                android.util.Log.d("AppTool", "Method 1 success: getLaunchIntentForPackage")
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return waitForAppLoaded(packageName, appName)
            }
            android.util.Log.d("AppTool", "Method 1 failed: getLaunchIntentForPackage returned null")

            // 方法2: 通过queryIntentActivities查找LAUNCHER Activity（更可靠）
            val queryResult = context.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    setPackage(packageName)
                },
                PackageManager.MATCH_DEFAULT_ONLY
            )
            android.util.Log.d("AppTool", "queryIntentActivities count: ${queryResult.size}")

            if (queryResult.isNotEmpty()) {
                val resolveInfo = queryResult.first()
                val activityName = resolveInfo.activityInfo.name
                val activityPackage = resolveInfo.activityInfo.packageName
                android.util.Log.d("AppTool", "Method 2: found $activityPackage/$activityName")
                intent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    setClassName(activityPackage, activityName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return waitForAppLoaded(packageName, appName)
            }

            // 方法3: 尝试获取所有MAIN/LAUNCHER activities（不限定包名）
            android.util.Log.d("AppTool", "Method 2 failed, trying Method 3")
            val allLaunchers = context.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                },
                PackageManager.GET_ACTIVITIES
            ).filter { it.activityInfo.packageName == packageName }

            android.util.Log.d("AppTool", "Method 3: found ${allLaunchers.size} activities for $packageName")
            if (allLaunchers.isNotEmpty()) {
                val resolveInfo = allLaunchers.first()
                val activityName = resolveInfo.activityInfo.name
                android.util.Log.d("AppTool", "Method 3: using $activityName")
                intent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    setClassName(packageName, activityName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return waitForAppLoaded(packageName, appName)
            }

            // 方法4: 打开应用详情页（后备方案）
            android.util.Log.w("AppTool", "All launch methods failed, opening settings")
            try {
                val viewIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = "package:$packageName".toUri()
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(viewIntent)
                return "无法直接启动 $appName，已打开其应用设置页面"
            } catch (e: Exception) {
                android.util.Log.e("AppTool", "Settings intent failed", e)
            }

            android.util.Log.e("AppTool", "launchApp failed: all methods exhausted")
            "启动失败: 无法启动应用 $appName ($packageName)，所有启动方式均失败"
        } catch (e: Exception) {
            android.util.Log.e("AppTool", "launchApp exception", e)
            android.util.Log.e("AppTool", "  StackTrace: ${e.stackTraceToString()}")
            "启动失败: ${e.message}"
        }
    }

    /**
     * 等待目标应用加载到前台
     * 通过无障碍服务轮询检测：前台包名是否切换到目标应用，且 UI 树有内容（界面已渲染）
     * 无障碍服务不可用时 fallback 到固定等待
     */
    private suspend fun waitForAppLoaded(packageName: String, appName: String): String {
        val maxWaitMs = 10_000L
        val pollIntervalMs = 500L
        val startTime = System.currentTimeMillis()
        var appLoaded = false

        // 轮询等待应用真正加载到前台
        while (System.currentTimeMillis() - startTime < maxWaitMs) {
            delay(pollIntervalMs)

            // 通过无障碍服务检查前台应用
            val checkResult = withContext(Dispatchers.Main) {
                val service = UITreeAccessibilityService.getInstance()
                if (service == null) {
                    return@withContext null // 无障碍服务不可用
                }
                val rootNode = service.rootInActiveWindow ?: return@withContext null
                try {
                    val foregroundPkg = rootNode.packageName?.toString() ?: ""
                    if (foregroundPkg == packageName) {
                        // 前台包名匹配，再检查 UI 树是否有内容（界面已渲染）
                        val uiTree = service.getUITree()
                        val hasContent = uiTree?.elements?.isNotEmpty() == true
                        Pair(foregroundPkg, hasContent)
                    } else {
                        Pair(foregroundPkg, false)
                    }
                } finally {
                    rootNode.recycle()
                }
            }

            // 无障碍服务不可用，fallback 到固定等待
            if (checkResult == null) {
                android.util.Log.d("AppTool", "AccessibilityService not available, fallback to fixed delay")
                delay(5000)
                return "已发送启动指令: $appName ($packageName)"
            }

            val (foregroundPkg, hasContent) = checkResult
            if (foregroundPkg == packageName && hasContent) {
                val elapsed = System.currentTimeMillis() - startTime
                android.util.Log.d("AppTool", "App loaded: $packageName in ${elapsed}ms")
                appLoaded = true
                break
            }

            android.util.Log.d("AppTool", "Waiting for $packageName, current foreground: $foregroundPkg, hasContent: $hasContent")
        }

        return if (appLoaded) {
            "已成功启动应用: $appName ($packageName)"
        } else {
            "已发送启动指令: $appName ($packageName)，应用可能仍在加载中（闪屏/广告页），可稍后用 getCurrentPageInfo 确认"
        }
    }

    /**
     * 打开应用详情页面
     * 注意：此操作需要用户授权确认
     */
    @ToolMethod(title = "打开应用设置", description = "打开指定应用的系统设置/详情页面")
    @DangerousOp(DangerousOperation.OPEN_APP_SETTINGS)
    fun openAppSettings(@ToolParam("packageName", description = "应用包名") packageName: String): String {
        // 安全验证
        val validation = SecurityValidator.validatePackageName(packageName)
        if (!validation.isValid) {
            android.util.Log.e("AppTool", "Package name validation failed: ${validation.errorMessage}")
            return "打开设置失败: 包名格式无效 (${validation.errorMessage})"
        }

        return try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = "package:$packageName".toUri()
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "已打开应用 $packageName 的设置页面"
        } catch (e: Exception) {
            "打开设置失败: ${e.message}"
        }
    }

    /**
     * 卸载指定应用
     * 注意：此操作需要用户授权确认，会跳转到系统卸载界面
     */
    @ToolMethod(title = "卸载应用", description = "卸载指定的应用(会弹出系统确认对话框)")
    @DangerousOp(DangerousOperation.UNINSTALL_APP)
    fun uninstallApp(@ToolParam("packageName", description = "应用包名") packageName: String): String {
        // 安全验证：检查包名格式
        val validation = SecurityValidator.validatePackageName(packageName)
        if (!validation.isValid) {
            android.util.Log.e("AppTool", "Package name validation failed: ${validation.errorMessage}")
            return "卸载失败: 包名格式无效 (${validation.errorMessage})"
        }

        // 安全验证：禁止卸载系统应用（静态+动态检查）
        if (SecurityValidator.isForbiddenPackage(context, packageName)) {
            android.util.Log.e("AppTool", "Attempted to uninstall system package: $packageName")
            return "卸载失败: 禁止卸载系统应用 $packageName"
        }

        return try {
            val intent = Intent(Intent.ACTION_DELETE).apply {
                data = "package:$packageName".toUri()
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "已跳转到 $packageName 的卸载确认页面"
        } catch (e: Exception) {
            "卸载失败: ${e.message}"
        }
    }

    /**
     * 获取应用权限列表
     * 注意：此操作需要用户授权
     */
    @ToolMethod(title = "查询应用权限", description = "获取指定应用请求的所有权限列表")
    @DangerousOp(DangerousOperation.QUERY_APP_INFO)
    fun getAppPermissions(@ToolParam("packageName", description = "应用包名") packageName: String): List<String> {
        return try {
            val packageInfo = context.packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
            packageInfo.requestedPermissions?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 检查应用是否请求了指定权限
     */
    fun hasAppPermission(
        @ToolParam("packageName") packageName: String,
        @ToolParam("permission") permission: String
    ): Boolean {
        return try {
            context.packageManager.checkPermission(permission, packageName) == PackageManager.PERMISSION_GRANTED
        } catch (e: Exception) {
            false
        }
    }
}