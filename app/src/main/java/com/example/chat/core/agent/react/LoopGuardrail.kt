package com.example.chat.core.agent.react

import android.util.Log
import com.example.chat.core.agent.context.ToolCallRecord
import com.example.chat.core.agent.humanassist.AskUserReason
import com.example.chat.core.agent.humanassist.FailureDetector
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.config.TerminateReason
import com.example.chat.core.agent.tool.ToolReflector
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ToolCall
import com.google.gson.Gson
import com.google.gson.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 循环护栏（Hermes 风格 tool_guardrails + turn_retry_state 合并）。
 *
 * 职责：
 * 1. 失败检测：工具循环 / UI 无变化时请求人工协助
 * 2. Stalled 反思：TerminationDetector 检出连续重复动作时注入反思消息
 * 3. 终止消息构建
 * 4. 内建工具参数解析（finish / ask_user / load_skill）
 * 5. 工具调用参数解析（通用 JSON → Map）
 *
 * 从 [ReactRunner] 抽取，供主循环和子代理复用。
 */
@Singleton
class LoopGuardrail @Inject constructor(
    private val toolReflector: ToolReflector,
    private val gson: Gson
) {
    companion object {
        private const val TAG = "LoopGuardrail"
        private const val FLOW_TAG = "AgentFlow"
    }

    // ─── 失败检测 ───

    /**
     * 检测工具循环或 UI 无变化。
     *
     * @return 非 null 时表示需要停止循环并返回该消息；null 表示继续执行。
     */
    suspend fun checkFailure(
        state: ReactLoopState,
        input: AgentInput,
        config: AgentConfig
    ): String? {
        val detection = FailureDetector.detect(state.toolCallHistory, state.stateSignatures)
        if (!detection.detected) return null

        if (state.replanCount >= config.maxReplanCount) {
            return "${detection.message}（已达最大协助次数）"
        }

        val reply = HumanAssistManager.askUser(
            sessionId = input.sessionId,
            reason = detection.reason ?: AskUserReason.LOOP_DETECTED,
            question = detection.message
        )
        return if (reply != null) {
            state.messages.add(APIMessage(role = "user", content = "【系统提示】检测到循环，用户指导：$reply"))
            state.replanCount++
            null
        } else {
            detection.message
        }
    }

    // ─── Stalled 反思 ───

    /**
     * Stalled 触发时把 [ToolReflector] 生成的反思文本以 user 消息注入回上下文，
     * 让 LLM 在下一轮自己换工具 / 换参数 / 走 finish。
     *
     * @return true 表示已注入反思消息；false 表示无素材可注入（外层应走真终止）
     */
    fun injectStalledReflection(
        state: ReactLoopState,
        toolCalls: List<ToolCall>,
        repeatedAction: String,
        input: AgentInput
    ): Boolean {
        val primaryTool = toolCalls.firstOrNull()?.function?.name
            ?: repeatedAction.substringBefore(":").substringBefore(",").takeIf { it.isNotBlank() }
            ?: return false

        val lastFailed = state.toolCallHistory.lastOrNull { !it.success }
        val layer = if (lastFailed != null) ToolReflector.Layer.SAME_ERROR
        else ToolReflector.Layer.SAME_ARGS

        val reflection = toolReflector.buildReflection(
            sessionId = input.sessionId,
            toolName = primaryTool,
            triggeredLayer = layer
        )

        val content = if (reflection != null) {
            "【系统反思】检测到连续重复动作「$repeatedAction」。$reflection\n" +
                "请在下一轮换工具 / 换参数 / 调用 finish 汇报当前进展，不要再重复同一动作。"
        } else {
            "【系统反思】检测到连续重复动作「$repeatedAction」。" +
                "请停下来分析：这个动作没有推进任务，应当换工具 / 换参数 / 调用 finish 汇报进展，避免继续重复。"
        }
        state.messages.add(APIMessage(role = "user", content = content))
        return true
    }

    // ─── 终止消息 ───

    fun buildTerminationMessage(reason: TerminateReason): String = when (reason) {
        is TerminateReason.ConfidenceReached -> "任务置信度已达标（${(reason.confidence * 100).toInt()}%），提前完成。"
        is TerminateReason.Stalled -> "检测到重复动作「${reason.repeatedAction}」，多次反思后仍无法绕过，停止执行。"
        TerminateReason.MaxStepsReached -> "任务执行步数超出限制，请缩小范围或分步进行。"
    }

    // ─── 内建工具参数解析 ───

    fun parseFinishAnswer(argsJson: String): String {
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            obj.get("answer")?.asString?.trim().orEmpty().ifEmpty { "（任务完成）" }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse finish.answer: ${e.message}")
            "（任务完成）"
        }
    }

    fun parseAskUserQuestion(argsJson: String): String {
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            obj.get("question")?.asString?.trim().orEmpty()
        } catch (e: Exception) {
            ""
        }
    }

    fun parseLoadSkillId(argsJson: String): String {
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            obj.get("skill_id")?.asString?.trim().orEmpty()
        } catch (e: Exception) {
            ""
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun parseArgsForRecord(argsJson: String): Map<String, Any?> {
        if (argsJson.isBlank()) return emptyMap()
        return try {
            gson.fromJson(argsJson, Map::class.java) as? Map<String, Any?> ?: emptyMap()
        } catch (e: Exception) {
            emptyMap()
        }
    }
}
