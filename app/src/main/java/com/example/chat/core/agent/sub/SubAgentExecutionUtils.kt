package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.infra.ObservationUtils
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.sub.model.DAGIterationRecord
import com.example.chat.core.agent.sub.model.SubAgentAction
import com.example.chat.core.agent.sub.model.ToolCallNode
import com.example.chat.core.agent.sub.model.ToolNodeOutput
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * SubAgent 共享执行工具方法集
 *
 * 从 SubAgent（LEGACY）和 SubAgentStatefulExecutor 中抽取的纯工具方法。
 * 消除了两个类之间约 70% 的代码重复。
 *
 * 设计原则：
 * - 所有方法均为纯函数或无状态工具方法
 * - 不持有任何实例状态（无 messageHistory、toolExecutor 等依赖）
 * - 可安全地在多个调用方之间共享
 *
 * 注意：decodeToolCalls 未抽取到此类，因为两个实现存在显著差异：
 * - SubAgent 使用 metaTools map 解码（支持元工具插件化）
 * - SubAgentStatefulExecutor 使用显式名称检查 + ExecuteToolsTool 鲁棒解析
 * 后续可统一为基于 Strategy 模式的解码器。
 */
object SubAgentExecutionUtils {

    private const val TAG = "SubAgentExecUtils"

    /**
     * 进展检测窗口大小
     *
     * 取值依据：
     * - 太小（如 3）：单次工具失败就会被误判为"无进展"，导致过早终止
     * - 太大（如 10）：真正卡死时需要更多轮才能检测到，浪费 token
     * - 5 是经验值：覆盖 2-3 轮工具调用 + 1-2 轮 LLM 思考，既能容忍偶发失败，
     *   又能在 2-3 轮内检测到真正的卡死状态
     */
    const val PROGRESS_WINDOW = 5

    /**
     * 预算弹性扩展策略
     *
     * 当子 Agent 步数用尽但仍在推进时，允许自动扩展步数。
     * - EXTENSION_STEPS: 每次扩展的步数
     * - MAX_EXTENSIONS: 最大扩展次数
     *
     * v4 新增：时间弹性扩展
     * - TIME_EXTENSION_MS: 每次扩展的超时时间（60秒）
     * - MAX_TIME_EXTENSIONS: 最大时间扩展次数
     * 每完成一轮有效迭代（有成功工具调用），自动延长超时上限，
     * 避免长任务因固定超时被截断
     */
    object BudgetExtension {
        const val EXTENSION_STEPS = 3
        const val MAX_EXTENSIONS = 2
        /** v4: 每次时间扩展增加的毫秒数（60秒） */
        const val TIME_EXTENSION_MS = 60_000L
        /** v4: 最大时间扩展次数 */
        const val MAX_TIME_EXTENSIONS = 3
    }

    /**
     * 解析 JSON 参数字符串为 Map
     */
    fun parseArgs(gson: Gson, argsJson: String): Map<String, Any?> {
        return try {
            gson.fromJson<Map<String, Any?>>(
                argsJson, object : TypeToken<Map<String, Any?>>() {}.type
            ) ?: emptyMap()
        } catch (e: Exception) {
            Log.w(TAG, "参数解析失败: ${e.message}")
            emptyMap()
        }
    }

    /**
     * 生成动作的人类可读描述（用于日志和回调）
     */
    fun describeAction(action: SubAgentAction): String {
        return when (action) {
            is SubAgentAction.Finish -> "finish: ${action.answer.take(50)}"
            is SubAgentAction.ExecuteSingle -> "tool: ${action.tool}"
            is SubAgentAction.ExecuteDAG -> "dag: ${action.nodes.joinToString(",") { it.tool }}"
            is SubAgentAction.AskUser -> "ask_user: ${action.question.take(50)}"
        }
    }

    /**
     * 构建 DAG 执行结果摘要，作为 tool response 返回给 LLM
     */
    fun buildDAGResultSummary(
        nodes: List<ToolCallNode>,
        outputs: Map<String, ToolNodeOutput>
    ): String {
        val sb = StringBuilder()
        for (node in nodes) {
            val output = outputs[node.id]
            val status = when {
                output == null -> "未执行"
                output.isError -> "失败"
                else -> "成功"
            }
            sb.appendLine("[${node.id}] ${node.tool} → $status: ${output?.result ?: "无结果"}")
        }
        return sb.toString()
    }

    /**
     * 聚合所有迭代中成功工具调用的结构化输出
     *
     * 输出结构（双通道）：
     * 1) **顶层字段提升**：把每次工具调用 output 里的字段直接 promote 到顶层 Map。
     *    例如工具 getLocation 返回 {city:"上海", lat:31.2}，则 aggregated["city"]="上海"。
     *    下游可以用 {{stepN.output.city}} 直接命中业务字段（这是 Planner 写占位符的常见写法）。
     * 2) **按工具名分组旁路**：同时把每个工具的完整结构化输出存到 aggregated["_byTool"][toolName]，
     *    供需要原始分组数据的场景使用，例如 {{stepN.output._byTool.getLocation.city}}。
     *
     * 同名冲突策略：
     * - 顶层字段：后写覆盖前（同一 sub-agent 内多次调用同字段名时，保留最近一次）。
     * - _byTool 子 Map：同工具多次调用时同样后写覆盖（与历史行为一致）。
     * - 完整数据始终保留在 _byTool 下，可作冲突时的兜底。
     *
     * 兜底：工具 output 为空但 result 非空时，把 result 字符串挂在 aggregated[toolName]
     * 与 aggregated["_byTool"][toolName]，保持对老式占位符 {{stepN.output.<toolName>}} 的兼容。
     *
     * 注意：`_byTool` 是保留字段，工具自身 output 中若有同名字段会被旁路覆盖。
     */
    fun aggregateStructuredOutput(history: List<DAGIterationRecord>): Map<String, Any?> {
        val aggregated = mutableMapOf<String, Any?>()
        val byTool = mutableMapOf<String, Any?>()

        for (record in history) {
            for ((nodeId, output) in record.results) {
                if (output.isError) continue
                val node = record.nodes.find { it.id == nodeId }
                val toolName = node?.tool ?: nodeId

                if (output.output.isNotEmpty()) {
                    // 1) 字段提升到顶层（后写覆盖前）
                    for ((field, value) in output.output) {
                        aggregated[field] = value
                    }
                    // 2) 按工具名归档完整结构化数据
                    byTool[toolName] = output.output
                } else if (output.result.isNotBlank()) {
                    // 兜底：无结构化数据时退回到工具名 → result 字符串映射
                    aggregated[toolName] = output.result
                    byTool[toolName] = output.result
                }
            }
        }

        if (byTool.isNotEmpty()) {
            aggregated["_byTool"] = byTool
        }
        return aggregated
    }

    /**
     * 构建部分完成的摘要（任务未完全完成时使用）
     */
    fun buildPartialSummary(history: List<DAGIterationRecord>): String {
        if (history.isEmpty()) return "任务未完成"
        val sb = StringBuilder("任务未完全完成。已执行 ${history.size} 轮:\n")
        for (record in history.takeLast(3)) {
            sb.appendLine("迭代 ${record.iteration}:")
            for ((nodeId, output) in record.results) {
                val node = record.nodes.find { it.id == nodeId }
                val status = if (output.isError) "失败" else "成功"
                sb.appendLine("  - [${node?.tool ?: nodeId}] $status: ${output.result.take(100)}")
            }
        }
        return sb.toString()
    }

    /**
     * 检查最近 PROGRESS_WINDOW 步是否有有效进展
     *
     * 进展定义：至少有 1 个成功的工具调用（非错误、非空 observation）
     */
    fun hasRecentProgress(reActSteps: List<ReActStep>): Boolean {
        val recent = reActSteps.takeLast(PROGRESS_WINDOW)
        if (recent.isEmpty()) return false

        return recent.any { step ->
            val obs = step.observation ?: ""
            val isError = ObservationUtils.isErrorObservation(obs) ||
                obs.contains("Error:") || obs.contains("error:")
            !isError && obs.isNotBlank()
        }
    }
}
