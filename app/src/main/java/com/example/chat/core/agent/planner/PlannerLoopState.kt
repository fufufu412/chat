package com.example.chat.core.agent.planner

import com.example.chat.core.agent.context.ToolCallRecord
import com.example.chat.core.protocol.APIMessage

/**
 * Planner-First 单循环的可变运行状态。
 *
 * 与旧 [com.example.chat.core.agent.orchestrator.OrchestratorAgent.TierExecutionState] 的核心差异：
 * - 不再分 planner/executor 两层 token，而是按"轮次"累加（每一次 LLM 调用 + 工具执行 = 一轮）
 * - 不再有 `replanCount`（hermes 风格 ReAct 单循环没有显式 replan，靠 LLM 自适应）
 * - 取而代之的是 `iterationCount` + `consecutiveFailureCount` 等可观测指标
 *
 * 该类在 `PlannerRunner.run()` 内构造，整轮共享，**不跨会话**。
 */
internal class PlannerLoopState(
    /** 完整消息历史（含 system / user / assistant / tool 四类） */
    val messages: MutableList<APIMessage> = mutableListOf(),
    /** 所有工具调用的结构化记录（替代 ReActStep 作为可观测序列） */
    val toolCallHistory: MutableList<ToolCallRecord> = mutableListOf(),
    /** 已经在 message history 中注入过 body 的 skill id 集合（lazy 注入去重） */
    val loadedSkills: MutableSet<String> = mutableSetOf(),
    /** 累计 LLM token 消耗（prompt + completion 之和，跨多轮累加） */
    var totalTokensUsed: Int = 0,
    /** 累计 prompt token 峰值（用于上下文窗口占用率） */
    var maxPromptTokens: Int = 0,
    /** 当前已执行的迭代轮次（每次 LLM 调用算一轮） */
    var iterationCount: Int = 0,
    /** 连续失败的工具调用数（用于 FailureDetector 渐进式干预） */
    var consecutiveFailureCount: Int = 0,
    /** 是否已经发出过预算警告（70% / 90% 阈值仅注入一次） */
    var warningInjectedAt70Percent: Boolean = false,
    var warningInjectedAt90Percent: Boolean = false
) {
    /**
     * 判定该 skill 是否需要 lazy 注入 SKILL.md body。
     *
     * 调用时会同时把 skillId 标记为已加载，确保同一 skill 后续工具调用不重复注入。
     */
    fun shouldLoadSkillBody(skillId: String): Boolean {
        if (skillId.isBlank()) return false
        if (skillId in loadedSkills) return false
        loadedSkills.add(skillId)
        return true
    }
}
