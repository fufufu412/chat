package com.example.chat.ui.chat.widget

import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.infra.cli.core.registry.GeneratedToolRegistryBridge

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
        set(value) {
            field = value
            ToolCardRenderer.get().skillLoader = value
        }

    /**
     * 由外部注入的 MCPManager 引用，用于将 MCP 工具名映射到服务器名称
     */
    var mcpManager: com.example.chat.core.protocol.MCPManager? = null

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
     * 构建灵动岛标题行（带参数感知）。
     *
     * 注意：特殊工具的参数感知标题已迁移到 [ToolCardRenderer]，
     * 此处保留简单兜底。
     */
    fun getTitle(toolName: String, arguments: String?): String {
        if (arguments.isNullOrBlank()) return getTitle(toolName)

        return when (toolName) {
            "planning" -> "正在规划任务"
            "spawn_agent" -> {
                val prompt = extractJsonField(arguments, "prompt")
                if (prompt != null) "子任务: ${truncate(prompt, 15)}" else getTitle(toolName)
            }
            "spawn_parallel" -> {
                val count = extractJsonField(arguments, "count")
                val hasDAG = extractJsonField(arguments, "has_dag") == "true"
                if (count != null) {
                    if (hasDAG) "依赖编排 $count 个子任务" else "并行 $count 个子任务"
                } else getTitle(toolName)
            }
            else -> getTitle(toolName)
        }
    }

    /**
     * 构建灵动岛上下文行（子智能体持续显示）
     * 显示子智能体名称 + 任务描述
     * 例如: "▸ 设备操控智能体 — 打开QQ音乐播放列表"
     *
     * 注意：特殊工具的上下文标签已迁移到 [ToolCardRenderer]。
     */
    fun getContextLabel(toolName: String, arguments: String?): String {
        if (arguments.isNullOrBlank()) return ""
        return when (toolName) {
            "planning" -> "▸ 编排器 — 规划执行步骤"
            "spawn_agent" -> {
                val skillId = extractJsonField(arguments, "skill_id")
                val prompt = extractJsonField(arguments, "prompt")
                val agentName = skillIdToAgentName(skillId)
                if (prompt != null) "▸ $agentName — ${truncate(prompt, 20)}" else ""
            }
            "spawn_parallel" -> {
                val count = extractJsonField(arguments, "count")
                val hasDAG = extractJsonField(arguments, "has_dag") == "true"
                if (count != null) {
                    if (hasDAG) "▸ 依赖编排 ${count} 个子任务" else "▸ 并行执行 ${count} 个子任务"
                } else ""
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
     * 构建灵动岛副标题行（带参数感知）。
     *
     * 注意：特殊工具的参数感知副标题已迁移到 [ToolCardRenderer]，
     * 此处保留简单兜底。
     */
    fun getSubtitle(toolName: String, arguments: String?): String {
        if (arguments.isNullOrBlank()) return getSubtitle(toolName)

        return when (toolName) {
            "planning" -> "任务规划 · 分析需求中"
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
     * 将工具名转换为灵动岛友好显示文本
     *
     * 优先级：
     * 1. KSP 生成的工具注册表（本地 LocalTool）
     * 2. MCP 服务器名称 + 工具名（如 "高德地图 · 天气查询"）
     * 3. 格式化原始工具名（如 "maps weather"）
     */
    fun getToolDisplayName(toolName: String): String {
        // 优先使用 KSP 生成本地工具的友好名
        val kspInfo = GeneratedToolRegistryBridge.displayInfo[toolName]
        if (kspInfo != null) return kspInfo.title

        // MCP 工具：关联服务器名称
        val serverId = mcpManager?.getServerIdByToolName(toolName)
        if (serverId != null) {
            val serverName = mcpManager?.getServerNameById(serverId)
            if (!serverName.isNullOrEmpty()) {
                return "$serverName · ${formatUnknownTool(toolName)}"
            }
        }

        // fallback：格式化原始工具名
        return formatUnknownTool(toolName)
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
            // 匹配 "field":"value"
            val pattern = Regex(""""$field"\s*:\s*"([^"]*?)"""")
            val match = pattern.find(json)
            if (match != null) {
                match.groupValues[1]
            } else {
                // 尝试匹配数字值或布尔值
                val literalPattern = Regex(""""$field"\s*:\s*(\w+)""")
                literalPattern.find(json)?.groupValues?.get(1)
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
