package com.example.chat.core.agent.infra

import android.util.Log
import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.model.ReActStep
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 上下文压缩器
 *
 * 当执行步骤过多时，将早期步骤压缩为摘要，只保留最近 N 步的完整记录。
 * 降低 prompt 中的 Token 消耗，同时保留关键决策信息。
 */
@Singleton
class ContextCompressor @Inject constructor(
    private val llmCaller: AgentLLMCaller
) {
    companion object {
        private const val TAG = "ContextCompressor"
        // 超过此步数时触发压缩
        const val COMPRESS_THRESHOLD = 5
        // 保留最近的完整步骤数
        const val KEEP_RECENT = 3
    }

    /**
     * 压缩执行记录
     *
     * 如果步骤数未超过阈值，原样返回。
     * 超过阈值时，将早期步骤压缩为一条摘要步骤 + 最近 N 步完整记录。
     *
     * @param steps 完整的执行步骤列表
     * @return 压缩后的步骤列表
     */
    suspend fun compress(steps: List<ReActStep>): List<ReActStep> {
        if (steps.size <= COMPRESS_THRESHOLD) return steps

        val toSummarize = steps.dropLast(KEEP_RECENT)
        val recentSteps = steps.takeLast(KEEP_RECENT)

        val summary = summarizeSteps(toSummarize)

        // 构造一个摘要步骤
        val summaryStep = ReActStep(
            index = 0,
            thought = "[前 ${toSummarize.size} 步摘要] $summary",
            action = null,
            observation = null,
            durationMs = 0
        )

        return listOf(summaryStep) + recentSteps
    }

    /**
     * 将多个步骤压缩为一段文字摘要
     *
     * 先尝试调用 LLM 做智能摘要，失败时回退到规则摘要。
     */
    private suspend fun summarizeSteps(steps: List<ReActStep>): String {
        val stepsText = buildStepsText(steps)

        // 尝试 LLM 摘要
        val llmSummary = try {
            llmCaller.call(
                systemPrompt = "你是一个精简摘要助手。将以下多步执行记录压缩为一段简洁的摘要（不超过200字），保留关键操作和结果，去掉细节。只输出摘要文本，不要任何格式标记。",
                userPrompt = stepsText
            )?.content
        } catch (e: Exception) {
            Log.w(TAG, "LLM 摘要失败，使用规则摘要: ${e.message}")
            null
        }

        return llmSummary ?: buildRuleSummary(steps)
    }

    /**
     * 规则摘要：逐步提取关键信息
     */
    private fun buildRuleSummary(steps: List<ReActStep>): String {
        return steps.joinToString("→") { step ->
            val actionDesc = when (step.action) {
                is AgentAction.ToolCall -> "${step.action.tool}()"
                is AgentAction.SpawnAgent -> "spawn_agent"
                is AgentAction.SpawnParallel -> "spawn_parallel"
                is AgentAction.Finish -> "finish"
                null -> "思考"
            }
            val resultSnippet = step.observation?.take(50)?.let { "=$it" } ?: ""
            "Step${step.index}:$actionDesc$resultSnippet"
        }
    }

    private fun buildStepsText(steps: List<ReActStep>): String {
        val sb = StringBuilder()
        for (step in steps) {
            sb.appendLine("Step ${step.index}: ${step.thought.take(200)}")
            if (step.action is AgentAction.ToolCall) {
                sb.appendLine("  Action: ${step.action.tool}")
            }
            if (step.observation != null) {
                sb.appendLine("  Result: ${step.observation.take(300)}")
            }
        }
        return sb.toString()
    }
}
