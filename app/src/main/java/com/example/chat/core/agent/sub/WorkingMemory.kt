package com.example.chat.core.agent.sub

/**
 * 子代理工作记忆：跨步骤持久化的结构化记忆
 * 用于 Plan-and-Execute 模式下追踪计划进度、关键发现和失败记录
 */
data class WorkingMemory(
    // 当前执行计划
    val plan: MutableList<PlanStep> = mutableListOf(),
    // 关键发现（结构化 KV，跨步骤可引用）
    val findings: MutableMap<String, String> = mutableMapOf(),
    // 当前状态摘要（每步更新，供 LLM 快速理解进度）
    var stateSummary: String = "",
    // 失败记录（避免重复尝试相同路径）
    val failedAttempts: MutableList<FailedAttempt> = mutableListOf()
) {
    companion object {
        private const val MAX_FINDINGS = 10
    }

    /** 记录一个关键发现，超出上限时合并最旧的条目 */
    fun addFinding(key: String, value: String) {
        if (findings.size >= MAX_FINDINGS && !findings.containsKey(key)) {
            // 移除最早插入的条目（LinkedHashMap 保序）
            val oldestKey = findings.keys.first()
            findings.remove(oldestKey)
        }
        findings[key] = value
    }

    /** 获取下一个待执行的计划步骤 */
    fun nextPendingStep(): PlanStep? =
        plan.firstOrNull { it.status == PlanStepStatus.PENDING }

    /** 所有步骤是否已完成（无 PENDING） */
    fun allStepsCompleted(): Boolean =
        plan.isNotEmpty() && plan.none { it.status == PlanStepStatus.PENDING }

    /** 连续失败步骤数 */
    fun consecutiveFailures(): Int {
        var count = 0
        for (step in plan.reversed()) {
            if (step.status == PlanStepStatus.FAILED) count++
            else if (step.status == PlanStepStatus.COMPLETED) break
        }
        return count
    }

    /** 格式化为 Prompt 注入文本 */
    fun formatForPrompt(): String {
        val sb = StringBuilder()
        sb.appendLine("## 工作记忆")

        // 计划进度
        if (plan.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("### 当前计划进度")
            for (step in plan) {
                val mark = when (step.status) {
                    PlanStepStatus.COMPLETED -> "[x]"
                    PlanStepStatus.FAILED -> "[!]"
                    PlanStepStatus.IN_PROGRESS -> "[>]"
                    PlanStepStatus.SKIPPED -> "[-]"
                    PlanStepStatus.PENDING -> "[ ]"
                }
                val suffix = step.result?.let { " → $it" } ?: ""
                sb.appendLine("- $mark ${step.id}: ${step.description}$suffix")
            }
        }

        // 关键发现
        if (findings.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("### 关键发现")
            for ((k, v) in findings) {
                sb.appendLine("- $k: ${v.take(200)}")
            }
        }

        // 失败记录
        if (failedAttempts.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("### 失败记录")
            for (fa in failedAttempts.takeLast(3)) {
                sb.appendLine("- ${fa.stepId} 使用 ${fa.tool} 失败：${fa.reason.take(100)}")
            }
        }

        // 当前状态
        if (stateSummary.isNotBlank()) {
            sb.appendLine()
            sb.appendLine("### 当前状态")
            sb.appendLine(stateSummary)
        }

        return sb.toString()
    }
}

data class PlanStep(
    val id: String,
    val description: String,
    val toolsHint: List<String> = emptyList(),
    var status: PlanStepStatus = PlanStepStatus.PENDING,
    var result: String? = null
)

enum class PlanStepStatus {
    PENDING, IN_PROGRESS, COMPLETED, FAILED, SKIPPED
}

data class FailedAttempt(
    val stepId: String,
    val tool: String,
    val reason: String
)
