package com.example.chat.core.agent.humanassist

/**
 * 请求用户协助的原因
 */
enum class AskUserReason {
    /** Agent 主动提问（工具调用 askUser） */
    AGENT_ASK,
    /** 重复操作检测（同一工具连续失败 ≥3 次） */
    LOOP_DETECTED,
    /** UI 状态无变化（连续操作后屏幕未变化 ≥5 次） */
    UI_UNCHANGED,
    /** Token 消耗过高（单任务 >10000） */
    TOKEN_OVERFLOW,
    /** 高风险操作被风险评估层阻断 */
    RISK_BLOCKED
}

/**
 * 人工协助请求
 */
data class HumanAssistRequest(
    val id: String,
    val sessionId: String,
    val reason: AskUserReason,
    val question: String,
    val options: List<String> = emptyList(),
    val context: String = "",
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * 人工协助响应
 */
data class HumanAssistResponse(
    val requestId: String,
    val userInput: String,
    val selectedOption: Int = -1,
    val dismissed: Boolean = false,
    val timestamp: Long = System.currentTimeMillis()
)
