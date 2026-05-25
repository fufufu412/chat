package com.example.chat.core.agent.gateway

import com.example.chat.core.agent.protocol.AgentRequest
import com.example.chat.core.agent.protocol.AgentSpec
import com.example.chat.core.agent.protocol.RequestAction

data class ValidationResult(
    val isValid: Boolean,
    val errors: List<String>
)

/**
 * 请求 Schema 验证器
 *
 * 在 Gateway 层拦截非法请求，避免传到执行层。
 * 验证逻辑包括字段完整性检查和 DAG 环检测。
 */
class RequestValidator {

    fun validate(request: AgentRequest): ValidationResult {
        val errors = mutableListOf<String>()

        when (val action = request.action) {
            is RequestAction.SpawnAgent -> {
                if (action.skillId.isBlank()) errors += "skill_id 不能为空"
                if (action.prompt.isBlank()) errors += "prompt 不能为空"
                if (action.maxSteps !in 1..50) errors += "max_steps 应在 [1,50] 范围内，当前值: ${action.maxSteps}"
            }
            is RequestAction.SpawnParallel -> {
                if (action.agents.isEmpty()) errors += "agents 列表不能为空"
                action.agents.forEachIndexed { index, agent ->
                    if (agent.skillId.isBlank()) errors += "agents[$index].skill_id 不能为空"
                    if (agent.prompt.isBlank()) errors += "agents[$index].prompt 不能为空"
                    if (agent.maxSteps !in 1..50) errors += "agents[$index].max_steps 应在 [1,50] 范围内"
                }
                validateDAG(action.agents, errors)
            }
            is RequestAction.Finish -> {
                if (action.answer.isBlank()) errors += "answer 不能为空"
            }
            is RequestAction.AskUser -> {
                if (action.question.isBlank()) errors += "question 不能为空"
            }
        }

        return ValidationResult(errors.isEmpty(), errors)
    }

    private fun validateDAG(agents: List<AgentSpec>, errors: MutableList<String>) {
        val hasAnyDep = agents.any { it.dependsOn.isNotEmpty() }
        if (!hasAnyDep) return

        val ids = agents.mapNotNull { it.id }.toSet()

        agents.forEachIndexed { index, agent ->
            for (dep in agent.dependsOn) {
                if (dep !in ids) {
                    errors += "agents[$index] 依赖的 '$dep' 不存在于 agents 列表中"
                }
            }
        }

        if (hasCycle(agents)) {
            // DAG 环不是硬错误——OrchestratorAgent 已有强制执行兜底
            // 但仍记录为警告
            errors += "DAG 存在循环依赖（将强制执行）"
        }
    }

    /**
     * 使用 Kahn 算法检测环
     */
    private fun hasCycle(agents: List<AgentSpec>): Boolean {
        val idToIndex = mutableMapOf<String, Int>()
        agents.forEachIndexed { index, agent ->
            agent.id?.let { idToIndex[it] = index }
        }

        val inDegree = IntArray(agents.size)
        val dependents = Array(agents.size) { mutableListOf<Int>() }

        agents.forEachIndexed { index, agent ->
            for (depId in agent.dependsOn) {
                val depIndex = idToIndex[depId] ?: continue
                inDegree[index]++
                dependents[depIndex].add(index)
            }
        }

        val queue = ArrayDeque<Int>()
        for (i in agents.indices) {
            if (inDegree[i] == 0) queue.add(i)
        }

        var processed = 0
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            processed++
            for (dep in dependents[node]) {
                inDegree[dep]--
                if (inDegree[dep] == 0) queue.add(dep)
            }
        }

        return processed < agents.size
    }
}
