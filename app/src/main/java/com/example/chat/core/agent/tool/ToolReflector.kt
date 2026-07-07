package com.example.chat.core.agent.tool

import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具反思层 — 在熔断触发时产出一条建议性的「反思文本」，
 * 由调用方拼接到 observation 末尾，让 LLM 在下一轮自主换方向。
 *
 * 设计原则（参考 Reflexion）：
 * - 不替模型决策：只暴露"已尝试过哪些路"+"建议方向"，由 LLM 自己换工具/换参/finish
 * - 不打断执行：工具该执行还得执行，反思只是附加观察
 * - 信息丰富：包含历史参数指纹摘要、错误类别、可选替代工具
 *
 * 维护一份"会话级 × 工具级"的历史调用记录（最近 N 条），用于反思文本组装。
 */
@Singleton
class ToolReflector @Inject constructor(
    private val agentConfigLoader: com.example.chat.core.agent.config.AgentConfigLoader,
    private val preferencesStorage: com.example.chat.infra.storage.PreferencesStorage
) {

    companion object {
        private const val TAG = "ToolReflector"
        /** 每 (session, tool) 保留的历史调用条数兜底（实际值来自 agent_config.json） */
        private const val DEFAULT_MAX_TRACE_PER_KEY = 8
    }

    /**
     * user-level 偏好 > agent_config.json 默认值（运行时生效）。
     * 每次读取实时从 prefs 取，无 user 值则回退 snapshot → 兜底常量。
     */
    private val maxTracePerKey: Int
        get() = agentConfigLoader.effectiveReflectorConfig(preferencesStorage).maxTracePerKey
            .takeIf { it > 0 } ?: DEFAULT_MAX_TRACE_PER_KEY

    /** 触发反思的熔断层级 */
    enum class Layer {
        /** Layer 1：同工具 + 同参数指纹连续失败（病态重复） */
        SAME_ARGS,
        /** Layer 2：同工具 + 同错误类别连续失败 */
        SAME_ERROR,
        /** Layer 3：同工具全维度连续失败（兜底） */
        TOOL_LEVEL
    }

    private data class CallTrace(
        val argsHash: String,
        val argsSummary: String,
        val category: ToolErrorCategory,
        val errorSnippet: String,
        val timestamp: Long
    )

    /** key = "$sessionId:$toolName" */
    private val history = ConcurrentHashMap<String, ArrayDeque<CallTrace>>()

    /**
     * 记录一次失败调用（无论是否触发熔断都应调用，用于积累反思素材）。
     */
    fun recordAttempt(
        sessionId: String,
        toolName: String,
        args: Map<String, Any?>,
        category: ToolErrorCategory,
        errorText: String
    ) {
        val trace = CallTrace(
            argsHash = ToolArgsFingerprint.compute(args),
            argsSummary = ToolArgsFingerprint.summarize(args),
            category = category,
            errorSnippet = errorText.take(120).replace("\n", " "),
            timestamp = System.currentTimeMillis()
        )
        val key = key(sessionId, toolName)
        val deque = history.computeIfAbsent(key) { ArrayDeque() }
        synchronized(deque) {
            deque.addLast(trace)
            while (deque.size > maxTracePerKey) deque.removeFirst()
        }
    }

    /**
     * 构建反思文本。
     *
     * @return 反思 markdown 文本；当历史为空时返回 null（外层应跳过注入）
     */
    fun buildReflection(
        sessionId: String,
        toolName: String,
        triggeredLayer: Layer,
        alternativeTools: List<String> = emptyList()
    ): String? {
        val key = key(sessionId, toolName)
        val deque = history[key] ?: return null
        val traces = synchronized(deque) { deque.toList() }
        if (traces.isEmpty()) return null

        val sb = StringBuilder()
        sb.appendLine()
        sb.appendLine("<reflection trigger=\"${triggeredLayer.name}\">")
        when (triggeredLayer) {
            Layer.SAME_ARGS -> {
                val last = traces.last()
                val sameHashCount = traces.count { it.argsHash == last.argsHash }
                sb.appendLine("检测到病态重复：工具 `$toolName` 用同一套参数（指纹 ${last.argsHash.take(8)}）已连续失败 $sameHashCount 次。")
                sb.appendLine("最后一次错误：${last.errorSnippet}")
            }
            Layer.SAME_ERROR -> {
                val last = traces.last()
                val sameCatCount = traces.count { it.category == last.category }
                sb.appendLine("检测到同类失败累积：工具 `$toolName` 在「${last.category.display}」类别上累计失败 $sameCatCount 次。")
            }
            Layer.TOOL_LEVEL -> {
                sb.appendLine("检测到工具失稳：工具 `$toolName` 在本会话内累计失败 ${traces.size} 次，已不再可靠。")
            }
        }

        sb.appendLine()
        sb.appendLine("已尝试过的参数路径：")
        traces.takeLast(5).forEachIndexed { i, t ->
            sb.appendLine("  ${i + 1}. [${t.category.display}] ${t.argsSummary} — ${t.errorSnippet}")
        }

        sb.appendLine()
        sb.appendLine("建议行动：")
        sb.appendLine(buildSuggestions(triggeredLayer, toolName, alternativeTools, traces.lastOrNull()?.category))
        sb.append("</reflection>")
        return sb.toString()
    }

    /**
     * 工具调用成功时，清理该 (session, tool) 的失败历史。
     * 避免成功后旧失败仍触发反思。
     */
    fun recordSuccess(sessionId: String, toolName: String) {
        history.remove(key(sessionId, toolName))
    }

    /** 清理整个 session 的所有反思素材 */
    fun resetSession(sessionId: String) {
        val prefix = "$sessionId:"
        history.keys.filter { it.startsWith(prefix) }.forEach { history.remove(it) }
    }

    fun resetAll() {
        history.clear()
    }

    // ─────────────────── 内部 ───────────────────

    private fun key(sessionId: String, toolName: String) = "$sessionId:$toolName"

    private fun buildSuggestions(
        layer: Layer,
        toolName: String,
        alternatives: List<String>,
        category: ToolErrorCategory?
    ): String = buildString {
        when (layer) {
            Layer.SAME_ARGS -> {
                append("  - 不要再用相同参数调用 `$toolName`，先思考为什么失败\n")
                append("  - 调整关键参数（如 query / path / selector / 坐标）后再试\n")
            }
            Layer.SAME_ERROR -> {
                when (category) {
                    ToolErrorCategory.PERMISSION -> append("  - 这是权限问题，重试无意义，应当 ask_user 向用户确认授权\n")
                    ToolErrorCategory.SCHEMA -> append("  - 参数 schema 不符，重新阅读工具描述并修正参数结构\n")
                    ToolErrorCategory.NOT_FOUND -> append("  - 目标不存在，换一个 query/path 或先用其它工具定位\n")
                    ToolErrorCategory.EMPTY -> append("  - 工具持续返回空，可能语义不匹配，换工具或换关键词\n")
                    ToolErrorCategory.TIMEOUT -> append("  - 持续超时，拆小任务或换更轻量的工具\n")
                    else -> append("  - 同类错误反复出现，停下来思考根因再继续\n")
                }
            }
            Layer.TOOL_LEVEL -> {
                append("  - `$toolName` 本会话不再可靠，避免继续调用\n")
            }
        }
        if (alternatives.isNotEmpty()) {
            append("  - 可选替代工具：")
            append(alternatives.joinToString(", ") { "`$it`" })
            append("\n")
        }
        append("  - 若无法绕过，调用 `ask_user` 向用户求助；明确无法完成时调用 `finish` 如实汇报")
    }
}
