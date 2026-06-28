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
 * 3. 为 LEAF 子代理注入配置中的 [blockedTools]（默认包含 delegate_tasks）；
 * 4. 支持外部传入 timeoutMs 覆盖全局默认值（供 DAG 任务级超时使用）。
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
        return createInternal(parentDepth, config, runDelegate)
    }

    /**
     * 创建子代理（带任务级超时覆盖）。
     *
     * @param parentDepth 父代理深度（根代理传入 0）
     * @param taskTimeoutMs 任务级超时毫秒（0 = 用全局 defaultTimeoutMs）
     * @param runDelegate 实际执行代理循环的函数（参数含子代理深度 + toolExecutionCallback）
     * @return 配置好的 [SubAgent] 实例
     */
    fun create(
        parentDepth: Int,
        taskTimeoutMs: Long,
        runDelegate: suspend (AgentInput, AgentConfig, String?, SkillScope, ContextSnapshot, Int, ResponseGenerator.ToolExecutionCallback?) -> AgentOutput
    ): SubAgent {
        val config = agentConfigLoader.effectiveDelegationConfig(preferencesStorage)
        return createInternal(parentDepth, config, runDelegate, taskTimeoutMs)
    }

    /**
     * 创建子代理（带完整委派配置）。
     *
     * 供 DelegateTaskExecutor 使用，传入已解析的 DelegationConfig，
     * 避免重复调用 effectiveDelegationConfig。
     *
     * @param parentDepth 父代理深度（根代理传入 0）
     * @param delegationConfig 已解析的委派配置
     * @param taskTimeoutMs 任务级超时毫秒（0 = 用 delegationConfig.defaultTimeoutMs）
     * @param runDelegate 实际执行代理循环的函数
     * @return 配置好的 [SubAgent] 实例
     */
    fun create(
        parentDepth: Int,
        delegationConfig: AgentConfigLoader.DelegationConfig,
        taskTimeoutMs: Long = 0L,
        runDelegate: suspend (AgentInput, AgentConfig, String?, SkillScope, ContextSnapshot, Int, ResponseGenerator.ToolExecutionCallback?) -> AgentOutput
    ): SubAgent {
        return createInternal(parentDepth, delegationConfig, runDelegate, taskTimeoutMs)
    }

    private fun createInternal(
        parentDepth: Int,
        config: AgentConfigLoader.DelegationConfig,
        runDelegate: suspend (AgentInput, AgentConfig, String?, SkillScope, ContextSnapshot, Int, ResponseGenerator.ToolExecutionCallback?) -> AgentOutput,
        taskTimeoutMs: Long = 0L
    ): SubAgent {
        val depth = parentDepth + 1
        val role = if (depth >= config.maxDepth) SubAgentRole.LEAF else SubAgentRole.ORCHESTRATOR
        val blockedTools = if (role == SubAgentRole.LEAF) {
            config.blockedTools.toSet()
        } else {
            emptySet()
        }
        // 任务级超时优先，否则用全局默认
        val effectiveTimeoutMs = if (taskTimeoutMs > 0L) taskTimeoutMs else config.defaultTimeoutMs

        return SubAgent(
            depth = depth,
            maxDepth = config.maxDepth,
            role = role,
            parentTraceId = null,
            blockedTools = blockedTools,
            timeoutMs = effectiveTimeoutMs,
            runDelegate = runDelegate
        )
    }
}
