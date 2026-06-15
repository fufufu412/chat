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
     */
    object BudgetExtension {
        const val EXTENSION_STEPS = 3
        const val MAX_EXTENSIONS = 2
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
     * 以工具名为 key，如果同一工具被调用多次，后者覆盖前者。
     * 这样下游通过 {{nodeId.output.getLatestNews}} 就能精确引用工具原始结构化数据，
     * 而不是靠 OutputExtractor 从 summary 文本里猜测。
     */
    fun aggregateStructuredOutput(history: List<DAGIterationRecord>): Map<String, Any?> {
        val aggregated = mutableMapOf<String, Any?>()
        for (record in history) {
            for ((nodeId, output) in record.results) {
                if (output.isError) continue
                val node = record.nodes.find { it.id == nodeId }
                val key = node?.tool ?: nodeId
                if (output.output.isNotEmpty()) {
                    aggregated[key] = output.output
                } else if (output.result.isNotBlank()) {
                    aggregated[key] = output.result
                }
            }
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
