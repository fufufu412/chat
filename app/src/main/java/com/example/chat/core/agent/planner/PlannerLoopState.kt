package com.example.chat.core.agent.planner

import com.example.chat.core.agent.context.ToolCallRecord
import com.example.chat.core.protocol.APIMessage

/**
 * Planner-First 单循环的可变运行状态。
 *
 * 该类在 `PlannerRunner.run()` 内构造，整轮共享，**不跨会话**。
 */
internal class PlannerLoopState(
    /** 完整消息历史（含 system / user / assistant / tool 四类） */
    val messages: MutableList<APIMessage> = mutableListOf(),
    /** 所有工具调用的结构化记录（替代 ReActStep 作为可观测序列） */
    val toolCallHistory: MutableList<ToolCallRecord> = mutableListOf(),
    /** FIFO: 当前激活的 skill id（同一时刻只有一个 skill 的完整 body 在上下文中） */
    var currentSkillId: String? = null,
    /** 当前激活 skill 声明的 extra 工具名（load_skill 新 skill 时清空重建，实现 FIFO 驱逐） */
    val activeSkillTools: MutableSet<String> = mutableSetOf(),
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
     * FIFO 加载 skill：如果切换为新 skill，驱逐旧 skill 的工具。
     * 返回 true 表示需要注入 body（新 skill 或切换 skill）。
     */
    fun activateSkill(skillId: String): Boolean {
        if (skillId.isBlank()) return false
        if (skillId == currentSkillId) return false // 同一 skill 不重复注入 body
        // FIFO 驱逐：清空旧 skill 的工具，为新 skill 腾空间
        if (currentSkillId != null) {
            activeSkillTools.clear()
        }
        currentSkillId = skillId
        return true
    }
}
