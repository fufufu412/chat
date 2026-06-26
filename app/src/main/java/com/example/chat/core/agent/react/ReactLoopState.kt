package com.example.chat.core.agent.react

import com.example.chat.core.agent.context.ToolCallRecord
import com.example.chat.core.agent.humanassist.FailureDetector
import com.example.chat.core.protocol.APIMessage

/**
 * ReAct 单循环的可变运行状态。
 *
 * 该类在 `ReactRunner.run()` 内构造，整轮共享，**不跨会话**。
 * 供同包内的拆分组件（BuiltinToolHandler / ReactContextManager / LoopGuardrail 等）访问。
 */
class ReactLoopState(
    /** 会话 ID,用于 JSONL 持久化(摘要、tool_call 历史),由 ReactRunner.run 注入 */
    val sessionId: String = "",
    /** 完整消息历史（含 system / user / assistant / tool 四类） */
    val messages: MutableList<APIMessage> = mutableListOf(),
    /** 所有工具调用的结构化记录（替代 ReActStep 作为可观测序列） */
    val toolCallHistory: MutableList<ToolCallRecord> = mutableListOf(),
    /** FIFO: 当前激活的 skill id（同一时刻只有一个 skill 的完整 body 在上下文中） */
    var currentSkillId: String? = null,
    /** 当前激活 skill 声明的 extra 工具名（load_skill 新 skill 时清空重建，实现 FIFO 驱逐） */
    val activeSkillTools: MutableSet<String> = mutableSetOf(),
    /** 已激活 skill 的脚本名映射（skillId → scripts 列表），用于 executeScript 的 enum 约束 */
    val skillScripts: MutableMap<String, List<String>> = mutableMapOf(),
    /** 累计 LLM token 消耗（prompt + completion 之和，跨多轮累加） */
    var totalTokensUsed: Int = 0,
    /** 累计 prompt token 峰值（用于上下文窗口占用率） */
    var maxPromptTokens: Int = 0,
    /** 当前已执行的迭代轮次（每次 LLM 调用算一轮） */
    var iterationCount: Int = 0,
    /** 连续失败的工具调用数（用于 FailureDetector 渐进式干预） */
    var consecutiveFailureCount: Int = 0,
    /** 失败检测触发的人工协助次数（受 AgentConfig.maxReplanCount 限制） */
    var replanCount: Int = 0,
    /**
     * Stalled 反思次数：TerminationDetector 检出连续重复动作时，
     * 不直接终止，而是通过 [com.example.chat.core.agent.tool.ToolReflector]
     * 注入一条反思消息让 LLM 自己换方向；此计数受 AgentConfig.maxReplanCount 限制，
     * 超限后才进入真终止。
     */
    var stalledReflectCount: Int = 0,
    /**
     * 最近一次上下文压缩产生的结构化摘要（用于迭代更新，避免重复压缩时丢失关键上下文）。
     * null 表示尚未发生过 LLM 摘要。
     */
    var lastContextSummary: String? = null,
    /** 工具 observation 提取出的 UI 状态签名序列，供 FailureDetector 检测循环 */
    val stateSignatures: MutableList<FailureDetector.StateSignature> = mutableListOf()
) {
    /**
     * FIFO 加载 skill：如果切换为新 skill，驱逐旧 skill 的工具。
     * 返回 true 表示需要注入 body（新 skill 或切换 skill）。
     *
     * @param scripts 该 skill 的脚本文件名列表，用于 executeScript 的 enum 约束
     */
    fun activateSkill(skillId: String, scripts: List<String> = emptyList()): Boolean {
        if (skillId.isBlank()) return false
        if (skillId == currentSkillId) return false // 同一 skill 不重复注入 body
        // FIFO 驱逐：清空旧 skill 的工具和脚本映射，为新 skill 腾空间
        if (currentSkillId != null) {
            activeSkillTools.clear()
            skillScripts.remove(currentSkillId)
        }
        currentSkillId = skillId
        if (scripts.isNotEmpty()) {
            skillScripts[skillId] = scripts
        }
        return true
    }
}
