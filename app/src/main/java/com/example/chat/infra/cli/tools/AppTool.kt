package com.example.chat.infra.cli.tools

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.net.toUri
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.infra.cli.anno.DangerousOp
import com.example.chat.infra.cli.anno.DangerousOperation
import com.example.chat.infra.cli.security.SecurityValidator
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import com.example.chat.infra.utils.AppInfoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 应用管理工具（Planner-First 精简版）。
 *
 * 仅保留 LLM 高频工具：searchApp、launchApp。
 * 内部查询方法已移至 [AppInfoProvider]。
 */
@Tool(name = "AppTool", category = "应用管理")
class AppTool(private val context: Context) {

    /** 根据关键词搜索已安装应用包名（模糊匹配，取 top-5） */
    @ToolMethod(title = "搜索应用包名", description = "根据应用名称关键词搜索已安装应用的包名，支持模糊匹配")
    fun searchApp(@ToolParam("keyword", description = "应用名称关键词，如\"微信\"、\"QQ音乐\"") keyword: String): String {
        if (keyword.isBlank()) return "搜索关键词不能为空"
        val pm = context.packageManager
        val lowerKw = keyword.lowercase()

        data class Hit(val appName: String, val packageName: String, val score: Int)

        val results = pm.getInstalledPackages(0).mapNotNull { pi ->
            val appName = try { pm.getApplicationLabel(pm.getApplicationInfo(pi.packageName, 0)).toString() } catch (_: Exception) { return@mapNotNull null }
            val lowerName = appName.lowercase()
            val lowerPkg = pi.packageName.lowercase()
            val score = when {
                lowerName == lowerKw -> 100
                lowerName.startsWith(lowerKw) -> 80
                lowerKw in lowerName -> 60
                lowerKw in lowerPkg -> 40
                lowerKw.length >= 2 && lowerKw.all { it in lowerName } -> 20
                else -> 0
            }
            if (score > 0) Hit(appName, pi.packageName, score) else null
        }.sortedByDescending { it.score }.take(5)

        if (results.isEmpty()) return "未找到与\"$keyword\"匹配的已安装应用"
        return results.joinToString("\n") { "${it.appName} → ${it.packageName}" }
            .let { "搜索\"$keyword\"：\n$it" }
    }

    /** 启动指定应用（含无障碍服务轮询确认） */
    @ToolMethod(title = "正在启动应用", description = "启动已安装的应用程序")
    @DangerousOp(DangerousOperation.LAUNCH_APP)
    suspend fun launchApp(@ToolParam("packageName", description = "应用包名") packageName: String): String {
        val validation = SecurityValidator.validatePackageName(packageName)
        if (!validation.isValid) return "启动失败: 包名格式无效"

        if (SecurityValidator.isForbiddenPackage(context, packageName)) return "启动失败: 禁止启动系统应用"

        val appName = AppInfoProvider.getAppName(context, packageName)

        // 检查是否已安装
        if (!AppInfoProvider.isAppInstalled(context, packageName)) return "启动失败: $appName 未安装"

        // 尝试多方法启动
        var intent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (intent == null) {
            val resolved = context.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER); setPackage(packageName) },
                PackageManager.MATCH_DEFAULT_ONLY
            )
            if (resolved.isNotEmpty()) {
                val ri = resolved.first().activityInfo
                intent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    setClassName(ri.packageName, ri.name)
                }
            }
        }

        return if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            waitForAppLoaded(packageName, appName)
        } else {
            // 后备：打开应用详情页
            try {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = "package:$packageName".toUri()
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
                "无法直接启动 $appName，已打开应用设置页"
            } catch (e: Exception) { "启动失败: 所有方法均失败" }
        }
    }

    private suspend fun waitForAppLoaded(packageName: String, appName: String): String {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < 10_000L) {
            delay(500)
            val check = withContext(Dispatchers.Main) {
                val svc = UITreeAccessibilityService.getInstance() ?: return@withContext null
                val root = svc.rootInActiveWindow ?: return@withContext null
                try {
                    val fgPkg = root.packageName?.toString() ?: ""
                    if (fgPkg == packageName && svc.getUITree()?.elements?.isNotEmpty() == true) true else null
                } finally { root.recycle() }
            }
            when (check) {
                true -> return "已成功启动: $appName ($packageName)"
                null -> { delay(5000); return "已发送启动指令: $appName，应用可能仍在加载中" }
                else -> {}
            }
        }
        return "已发送启动指令: $appName"
    }
}
