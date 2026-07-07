package com.example.chat.ui.chat.widget

import com.example.chat.infra.cli.core.registry.GeneratedToolRegistryBridge

/**
 * 工具卡片渲染器（策略模式 + 注册表模式）。
 *
 * 设计目标：
 * - 新增工具类型无需修改已有卡片渲染代码，符合开闭原则
 * - 默认从 KSP 生成的注册表自动获取参数展示规则
 * - 特殊工具可注册自定义渲染器覆盖默认行为
 * - 统一产出 [CardContent]，供 TaskCardView / TypingMessageViewHolder 消费
 *
 * 使用方式：
 * ```
 * val content = ToolCardRenderer.get().render("searchApp", "{\"keyword\":\"微信\"}")
 * // content.title = "搜索应用包名"
 * // content.subtitle = "微信"          // 单参数工具：值直接作为副标题
 * // content.paramLines = emptyList()   // 默认不展开参数行
 * ```
 */
class ToolCardRenderer private constructor() {

    /**
     * 工具卡片内容（各视图层统一消费）
     */
    data class CardContent(
        /** 卡片主标题 */
        val title: String,
        /** 副标题（分类 · 工具名） */
        val subtitle: String,
        /** 参数展示行（键值对横排） */
        val paramLines: List<ParamLine> = emptyList(),
        /** 灵动岛上下文行 */
        val contextLabel: String = "",
        /** 摘要/结果文本（Success/Error 状态使用） */
        val summary: String = ""
    )

    /**
     * 参数展示行
     */
    data class ParamLine(
        /** 参数中文描述 */
        val label: String,
        /** 参数值 */
        val value: String
    )

    /**
     * 自定义渲染器注册表。
     * key: 工具名；value: (arguments?) -> CardContent?
     *
     * 返回 null 时回退到默认渲染。
     */
    private val customRenderers = mutableMapOf<String, (String?) -> CardContent?>()

    /**
     * 注册自定义渲染器。
     *
     * 新增工具类型只需调用 register，无需修改 TaskCardView / TypingMessageViewHolder。
     */
    fun register(toolName: String, renderer: (String?) -> CardContent?) {
        customRenderers[toolName] = renderer
    }

    /**
     * 渲染工具卡片内容。
     */
    fun render(toolName: String, arguments: String?): CardContent {
        // 1. 优先使用自定义渲染器
        val custom = customRenderers[toolName]?.invoke(arguments)
        if (custom != null) return custom

        // 2. 默认：从 KSP 注册表获取参数展示规则
        return renderDefault(toolName, arguments)
    }

    /**
     * 默认渲染：标题为工具友好名，副标题优先显示参数值。
     *
     * - 单参数工具：subtitle = 参数值
     * - 多参数工具：subtitle = name1=value1, name2=value2（紧凑形式）
     * - 无参数或无法解析参数：subtitle = 分类 · 工具名
     *
     * 参数描述（description）不再作为 UI 标签显示，仅用于 LLM function schema。
     */
    private fun renderDefault(toolName: String, arguments: String?): CardContent {
        val baseTitle = ToolDisplayInfo.getTitle(toolName)
        val paramDefs = GeneratedToolRegistryBridge.paramDisplayInfo[toolName] ?: emptyList()
        val argsMap = if (arguments.isNullOrBlank()) emptyMap() else parseArgsLight(arguments)

        return CardContent(
            title = baseTitle,
            subtitle = buildValueSubtitle(paramDefs, argsMap)
                ?: ToolDisplayInfo.getSubtitle(toolName),
            paramLines = emptyList(),
            contextLabel = ""
        )
    }

    /**
     * 从参数定义和 arguments JSON 构建“值优先”的副标题。
     */
    private fun buildValueSubtitle(
        paramDefs: List<GeneratedToolRegistryBridge.ParamDisplayEntry>,
        argsMap: Map<String, Any?>
    ): String? {
        if (paramDefs.isEmpty()) return null

        val entries = paramDefs.mapNotNull { def ->
            val rawValue = argsMap[def.name] ?: return@mapNotNull null
            val value = when (rawValue) {
                is String -> rawValue
                else -> rawValue.toString()
            }
            if (value.isBlank()) return@mapNotNull null
            def.name to value
        }
        if (entries.isEmpty()) return null

        return if (entries.size == 1) {
            entries[0].second
        } else {
            entries.joinToString(", ") { "${it.first}=${it.second}" }
        }
    }

    // ===================== 工具函数 =====================

    /**
     * 轻量解析 JSON 参数为 Map。
     */
    private fun parseArgsLight(json: String): Map<String, Any?> {
        return try {
            val map = mutableMapOf<String, Any?>()
            // 匹配 "field":"value"
            val stringPattern = Regex(""""([^"]+)"\s*:\s*"([^"]*?)"""")
            stringPattern.findAll(json).forEach { match ->
                map[match.groupValues[1]] = match.groupValues[2]
            }
            // 匹配数字/布尔
            val literalPattern = Regex(""""([^"]+)"\s*:\s*(\w+)""")
            literalPattern.findAll(json).forEach { match ->
                val key = match.groupValues[1]
                val value = match.groupValues[2]
                if (key !in map) {
                    map[key] = value
                }
            }
            map
        } catch (e: Exception) {
            emptyMap()
        }
    }

    companion object {
        /**
         * 全局单例实例。
         *
         * 应用中只应有一个渲染器，保证注册表统一。
         */
        @Volatile
        private var instance: ToolCardRenderer? = null

        fun get(): ToolCardRenderer {
            return instance ?: synchronized(this) {
                instance ?: ToolCardRenderer().also {
                    instance = it
                }
            }
        }

        /**
         * 主要用于测试：替换/重置实例。
         */
        fun setInstance(renderer: ToolCardRenderer?) {
            instance = renderer
        }
    }
}
