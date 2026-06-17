package com.example.chat.core.agent.model.subagent

import com.example.chat.core.error.AgentError

/**
 * 子代理失败的结构化描述
 *
 * 替代裸 Boolean(success=false)，携带：
 * - 失败分类（决定是自动重试 / 重新规划 / 询问用户）
 * - 失败位置（哪个迭代、哪个工具）
 * - 给 Planner 看的修复建议
 * - 原始错误（用于日志/审计）
 *
 * 为什么需要这个：
 * 旧实现把子代理失败压缩成 `success: Boolean`，编排器无法区分「网络抖动」和「权限被拒」，
 * 对所有失败都走 replan，浪费 token 且容易丢失已完成的产出。
 * 本结构让编排器按分类路由：
 * - TRANSIENT     → 快速续跑（复用 steps / partialOutputs）
 * - RECOVERABLE   → 注入资产清单的 replan
 * - PERMANENT     → 立即 ask_user 或放弃
 * - UNKNOWN       → 走默认 replan 路径
 *
 * @see FailureClassifier 构造入口（纯函数）
 * @see PartialOutput     失败时已产出的可复用资产
 */
data class SubAgentFailure(
    /** 失败发生的迭代（0-based，与 ReActStep.index 对齐） */
    val failedAtIteration: Int,
    /** 失败分类 —— 决定编排器如何路由 */
    val category: Category,
    /** 失败的工具名（如果是工具错误）；子代理级失败时为 null */
    val toolName: String? = null,
    /** 原始错误摘要（用于日志，不超过 500 字符） */
    val rawError: String,
    /** AgentError 分类后的结构化错误（如果有） */
    val agentError: AgentError? = null,
    /** 给 Planner 看的修复建议（纯文本，由 FailureClassifier 生成，无需 LLM） */
    val replanHint: String,
    /** 是否可自动重试（无需 Planner 干预） */
    val retriable: Boolean = false
) {
    /**
     * 失败分类
     */
    enum class Category {
        /**
         * 瞬时错误 —— 网络超时、连接失败、5xx 等。
         * 通常自动重试（最多 N 次）即可恢复，编排器走快速续跑。
         */
        TRANSIENT,

        /**
         * 可恢复错误 —— 工具返回了非预期结果、子代理卡在死循环等。
         * 需要 Planner 调整策略后重新规划。注入资产清单让 Planner 复用已有产出。
         */
        RECOVERABLE,

        /**
         * 永久错误 —— 权限被拒、资源不存在、参数非法。
         * Planner 重新规划也救不了，需要 ask_user 或直接放弃。
         */
        PERMANENT,

        /**
         * 未知错误 —— 异常崩溃、无法分类的 bug。
         * 走默认 replan 路径，同时上报日志便于排查。
         */
        UNKNOWN
    }
}
