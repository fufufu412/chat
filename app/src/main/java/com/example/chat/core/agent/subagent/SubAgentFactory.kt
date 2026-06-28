package com.example.chat.core.agent.subagent

import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.react.ContextSnapshot
import com.example.chat.core.agent.skill.SkillScope
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.infra.storage.PreferencesStorage
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 子代理工厂。
 *
 * 根据当前 [agent_config.json] + [PreferencesStorage] 中的委派配置创建 [SubAgent]。
 * 职责：
 * 1. 自动计算子代理深度（parentDepth + 1）；
 * 2. 根据剩余深度决定角色：
 *    - 若创建后深度已等于最大深度，则角色为 [SubAgentRole.LEAF]；
 *    - 否则为 [SubAgentRole.ORCHESTRATOR]；
 * 3. 为 LEAF 子代理注入配置中的 [blockedTools]（默认包含 delegate_tasks）。
 */
@Singleton
class SubAgentFactory @Inject constructor(
    private val agentConfigLoader: AgentConfigLoader,
    private val preferencesStorage: PreferencesStorage
) {

    /**
     * 创建子代理。
     *
     * @param parentDepth 父代理深度（根代理传入 0）
     * @param runDelegate 实际执行代理循环的函数（参数含子代理深度 + toolExecutionCallback）
     * @return 配置好的 [SubAgent] 实例
     */
    fun create(
        parentDepth: Int,
        runDelegate: suspend (AgentInput, AgentConfig, String?, SkillScope, ContextSnapshot, Int, ResponseGenerator.ToolExecutionCallback?) -> AgentOutput
    ): SubAgent {
        val config = agentConfigLoader.effectiveDelegationConfig(preferencesStorage)
        val depth = parentDepth + 1
        val role = if (depth >= config.maxDepth) SubAgentRole.LEAF else SubAgentRole.ORCHESTRATOR
        val blockedTools = if (role == SubAgentRole.LEAF) {
            config.blockedTools.toSet()
        } else {
            emptySet()
        }

        return SubAgent(
            depth = depth,
            maxDepth = config.maxDepth,
            role = role,
            parentTraceId = null,
            blockedTools = blockedTools,
            timeoutMs = config.defaultTimeoutMs,
            runDelegate = runDelegate
        )
    }
}
