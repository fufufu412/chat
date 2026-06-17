package com.example.chat.core.agent.model.subagent

/**
 * 子代理在执行过程中产出的可复用资产
 *
 * 关键问题：子代理中途失败时，**已完成的工具调用结果如何活下来进入下一轮**？
 * 答：通过本结构携带，由 ContinuationManager 缓存，下次 replan 时由
 *     OrchestratorAgent.buildReplanPrompt 渲染到 Planner prompt，让 Planner
 *     知道「这些已就绪，不必重做」。
 *
 * 设计要点：
 * - 跨迭代：同一 key 的多次产出，后者覆盖前者（避免冗余）
 * - 可降级：confidence 字段让 Planner 决定是否完全信任
 * - 可禁用：reusable=false 表示「此次失败可能是脏数据，下轮重做」
 * - 渲染限长：[renderForPrompt] 自带 2000 字符截断 + Markdown 包裹
 *
 * @see SubAgentResult.partialOutputs  容器（List<PartialOutput>）
 * @see com.example.chat.core.agent.orchestrator.ContinuationManager  跨 replan 缓存
 */
data class PartialOutput(
    /**
     * 业务键（如 "search_results"、"user_profile"）。
     * 同 skill 范围内要求唯一；冲突时按 producedAt 倒序保留最新。
     */
    val key: String,

    /**
     * 产出值（任意可序列化类型 / 字符串）。
     * 渲染时调用 toString() 并截断到 2000 字符。
     */
    val value: Any?,

    /**
     * 产出源标识（用于追踪），格式："step{迭代}_{工具名}"。
     * 例如 "step3_searchWeb" 表示第 3 次迭代由 searchWeb 工具产出。
     */
    val source: String,

    /**
     * 工具名（如果是工具产出）；子代理主动计算（如数据聚合）时为 null
     */
    val toolName: String? = null,

    /**
     * 产出时间（epoch millis）
     */
    val producedAt: Long = System.currentTimeMillis(),

    /**
     * 信心度 0.0~1.0。
     * 1.0 = 完全可信（如 createFile 返回的字段）
     * 0.5~0.8 = 工具返回但可能解析错误
     * <0.5 = 可疑数据
     */
    val confidence: Float = 1.0f,

    /**
     * 是否可跨 replan 复用。
     * false 表示此次失败可能是脏数据，下轮 planner 应重新执行。
     * 例：写入本地文件返回了「成功」但文件实际损坏，reusable=false
     */
    val reusable: Boolean = true
) {
    init {
        require(key.isNotBlank()) { "PartialOutput.key 不能为空" }
        require(confidence in 0.0f..1.0f) { "confidence 必须在 [0.0, 1.0] 区间" }
    }

    /**
     * 渲染为 Planner 可见的 Markdown 片段
     *
     * 限制单条 ≤ 2000 字符；reusable=false 额外标注 ⚠️ 提示 Planner 谨慎采用
     */
    fun renderForPrompt(maxValueChars: Int = 2000): String = buildString {
        append("### ")
        append(key)
        if (toolName != null) append(" (via $toolName)")
        if (confidence < 1.0f) append(" [confidence=${"%.1f".format(confidence)}]")
        if (!reusable) append(" ⚠️ 不可复用")
        appendLine()
        appendLine("```")
        val rendered = value?.toString()?.take(maxValueChars) ?: "<null>"
        appendLine(rendered)
        if ((value?.toString()?.length ?: 0) > maxValueChars) {
            appendLine("... [已截断]")
        }
        appendLine("```")
    }

    companion object {
        /**
         * 生成业务键的工具方法
         * 约定：同 skill 下「toolName + #序号」保证唯一
         */
        fun keyFor(toolName: String, index: Int = 0): String =
            if (index == 0) toolName else "${toolName}_#$index"
    }
}
