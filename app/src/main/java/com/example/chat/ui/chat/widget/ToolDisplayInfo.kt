package com.example.chat.ui.chat.widget

import com.example.chat.infra.cli.core.registry.GeneratedToolRegistryBridge

/**
 * 工具名 → 友好显示信息映射
 *
 * 为灵动岛提供中文友好的工具描述和分类信息。
 *
 * 注意：参数感知的标题/副标题渲染已迁移到 [ToolCardRenderer]，
 * 此处仅保留基础（无参数）的标题/副标题查询。
 */
object ToolDisplayInfo {

    data class DisplayInfo(
        val title: String,      // 友好描述，如 "正在启动应用"
        val category: String    // 分类标签，如 "应用管理"
    )

    private val toolMap = mapOf(
        // 遗留/非 KSP 管理工具兜底（保留最小硬编码，新增工具优先用 KSP 注册）
        "spawn_agent" to DisplayInfo("分派子任务", "任务编排"),
        "spawn_parallel" to DisplayInfo("并行执行任务", "任务编排"),
        "planning" to DisplayInfo("正在规划任务", "任务规划")
    )

    /**
     * 根据工具名获取友好显示信息（优先使用 KSP 生成数据）
     */
    fun getDisplayInfo(toolName: String): DisplayInfo {
        GeneratedToolRegistryBridge.displayInfo[toolName]?.let {
            return DisplayInfo(it.title, it.category)
        }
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
     * 构建灵动岛副标题行: 分类 · 工具名
     */
    fun getSubtitle(toolName: String): String {
        val info = getDisplayInfo(toolName)
        return "${info.category} · $toolName"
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
