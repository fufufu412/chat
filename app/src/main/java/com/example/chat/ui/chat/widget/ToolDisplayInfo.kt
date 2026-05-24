package com.example.chat.ui.chat.widget

import com.example.chat.core.agent.skill.AgentSkillLoader

/**
 * 工具名 → 友好显示信息映射
 *
 * 为灵动岛提供中文友好的工具描述和分类信息。
 */
object ToolDisplayInfo {

    /**
     * 由外部注入的 AgentSkillLoader 引用，用于从 skill 元数据动态获取名称
     */
    var skillLoader: AgentSkillLoader? = null

    data class DisplayInfo(
        val title: String,      // 友好描述，如 "正在启动应用"
        val category: String    // 分类标签，如 "应用管理"
    )

    private val toolMap = mapOf(
        // 应用管理
        "launchApp" to DisplayInfo("正在启动应用", "应用管理"),
        "openAppSettings" to DisplayInfo("打开应用设置", "应用管理"),
        "getInstalledApps" to DisplayInfo("获取应用列表", "应用管理"),
        "getAppInfo" to DisplayInfo("查询应用信息", "应用管理"),
        "uninstallApp" to DisplayInfo("卸载应用", "应用管理"),
        "isAppInstalled" to DisplayInfo("检查应用安装", "应用管理"),
        "getAppPermissions" to DisplayInfo("查询应用权限", "应用管理"),

        // 提醒与定时
        "createOneTimeReminder" to DisplayInfo("创建提醒", "定时提醒"),
        "createDailyReminder" to DisplayInfo("创建每日提醒", "定时提醒"),
        "createIntervalReminder" to DisplayInfo("创建间隔提醒", "定时提醒"),
        "cancelReminder" to DisplayInfo("取消提醒", "定时提醒"),

        // 屏幕感知
        "captureScreen" to DisplayInfo("正在截屏", "屏幕感知"),
        "getUITree" to DisplayInfo("获取 UI 树", "屏幕感知"),
        "analyzeScreenshot" to DisplayInfo("视觉分析截图", "屏幕感知"),

        // Shell 交互
        "tap" to DisplayInfo("点击屏幕", "设备操控"),
        "longPress" to DisplayInfo("长按屏幕", "设备操控"),
        "swipe" to DisplayInfo("滑动屏幕", "设备操控"),
        "inputText" to DisplayInfo("输入文本", "设备操控"),
        "keyEvent" to DisplayInfo("发送按键", "设备操控"),
        "startActivity" to DisplayInfo("启动页面", "设备操控"),
        "executeCommand" to DisplayInfo("执行命令", "设备操控"),

        // 信息获取
        "getLatestNews" to DisplayInfo("获取最新新闻", "信息获取"),
        "getSportsNews" to DisplayInfo("获取体育新闻", "信息获取"),
        "getTechNews" to DisplayInfo("获取科技新闻", "信息获取"),
        "getEntertainmentNews" to DisplayInfo("获取娱乐新闻", "信息获取"),
        "getHealthNews" to DisplayInfo("获取健康新闻", "信息获取"),
        "getBusinessNews" to DisplayInfo("获取财经新闻", "信息获取"),
        "getLocation" to DisplayInfo("获取位置", "信息获取"),

        // 编排器动作
        "spawn_agent" to DisplayInfo("分派子任务", "任务编排"),
        "spawn_parallel" to DisplayInfo("并行执行任务", "任务编排")
    )

    /**
     * 根据工具名获取友好显示信息
     */
    fun getDisplayInfo(toolName: String): DisplayInfo {
        return toolMap[toolName] ?: DisplayInfo(
            title = formatUnknownTool(toolName),
            category = "工具调用"
        )
    }

    /**
     * 构建灵动岛标题行: 友好描述
     */
    fun getTitle(toolName: String): String {
        return getDisplayInfo(toolName).title
    }

    /**
     * 构建灵动岛标题行（带参数感知）
     * 对子智能体任务，从 arguments 中提取任务摘要作为标题
     */
    fun getTitle(toolName: String, arguments: String?): String {
        if (arguments.isNullOrBlank()) return getTitle(toolName)

        return when (toolName) {
            "spawn_agent" -> {
                val prompt = extractJsonField(arguments, "prompt")
                if (prompt != null) "子任务: ${truncate(prompt, 15)}" else getTitle(toolName)
            }
            "spawn_parallel" -> {
                val count = extractJsonField(arguments, "count")
                if (count != null) "并行 ${count} 个子任务" else getTitle(toolName)
            }
            else -> getTitle(toolName)
        }
    }

    /**
     * 构建灵动岛上下文行（子智能体持续显示）
     * 显示子智能体名称 + 任务描述
     * 例如: "▸ 设备操控智能体 — 打开QQ音乐播放列表"
     */
    fun getContextLabel(toolName: String, arguments: String?): String {
        if (arguments.isNullOrBlank()) return ""
        return when (toolName) {
            "spawn_agent" -> {
                val skillId = extractJsonField(arguments, "skill_id")
                val prompt = extractJsonField(arguments, "prompt")
                val agentName = skillIdToAgentName(skillId)
                if (prompt != null) "▸ $agentName — ${truncate(prompt, 20)}" else ""
            }
            "spawn_parallel" -> {
                val count = extractJsonField(arguments, "count")
                if (count != null) "▸ 并行执行 ${count} 个子任务" else ""
            }
            else -> ""
        }
    }

    /**
     * skillId → 子智能体名称（从 skill 元数据动态获取）
     */
    private fun skillIdToAgentName(skillId: String?): String {
        if (skillId.isNullOrEmpty()) return "子智能体"
        val entry = skillLoader?.loadSkillEntry(skillId)
        if (entry != null) {
            val name = entry.metadata.name
            return if (name.isNotEmpty()) "${name}智能体" else "子智能体"
        }
        return "子智能体"
    }

    /**
     * 构建灵动岛副标题行: 分类 · 工具名
     */
    fun getSubtitle(toolName: String): String {
        val info = getDisplayInfo(toolName)
        return "${info.category} · $toolName"
    }

    /**
     * 构建灵动岛副标题行（带参数感知）
     * 对子智能体任务，显示任务详情
     */
    fun getSubtitle(toolName: String, arguments: String?): String {
        if (arguments.isNullOrBlank()) return getSubtitle(toolName)

        return when (toolName) {
            "spawn_agent" -> {
                val skillId = extractJsonField(arguments, "skill_id")
                val prompt = extractJsonField(arguments, "prompt")
                val skillLabel = formatSkillId(skillId)
                if (prompt != null) "$skillLabel · ${truncate(prompt, 20)}" else getSubtitle(toolName)
            }
            "spawn_parallel" -> {
                val prompts = extractJsonArrayField(arguments, "prompts")
                if (prompts.isNotEmpty()) {
                    "任务编排 · ${prompts.joinToString("、") { truncate(it, 10) }}"
                } else getSubtitle(toolName)
            }
            else -> getSubtitle(toolName)
        }
    }

    /**
     * 格式化 skillId 为中文标签（从 skill 元数据动态获取）
     */
    private fun formatSkillId(skillId: String?): String {
        if (skillId.isNullOrEmpty()) return "任务编排"
        val entry = skillLoader?.loadSkillEntry(skillId)
        if (entry != null) {
            val name = entry.metadata.name
            return name.ifEmpty { "任务编排" }
        }
        return "任务编排"
    }

    /**
     * 截断文本
     */
    private fun truncate(text: String, maxLen: Int): String {
        return if (text.length > maxLen) text.take(maxLen) + "…" else text
    }

    /**
     * 从 JSON 字符串中提取字段值（轻量解析，避免引入 Gson 依赖）
     */
    private fun extractJsonField(json: String, field: String): String? {
        return try {
            // 匹配 "field":"value" 或 "field":number
            val pattern = Regex(""""$field"\s*:\s*"([^"]*?)"""")
            val match = pattern.find(json)
            if (match != null) {
                match.groupValues[1]
            } else {
                // 尝试匹配数字值
                val numPattern = Regex(""""$field"\s*:\s*(\d+)""")
                numPattern.find(json)?.groupValues?.get(1)
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 从 JSON 字符串中提取数组字段
     */
    private fun extractJsonArrayField(json: String, field: String): List<String> {
        return try {
            val pattern = Regex(""""$field"\s*:\s*\[([^\]]*)]""")
            val match = pattern.find(json) ?: return emptyList()
            val arrayContent = match.groupValues[1]
            Regex(""""([^"]*?)"""").findAll(arrayContent).map { it.groupValues[1] }.toList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 格式化未知工具名为可读形式
     */
    private fun formatUnknownTool(name: String): String {
        // MCP 工具名通常带下划线或连字符
        val readable = name
            .replace("_", " ")
            .replace("-", " ")
            .replace("([a-z])([A-Z])".toRegex(), "$1 $2")
            .trim()
        return if (readable.length > 15) readable.take(15) + "…" else readable
    }
}
