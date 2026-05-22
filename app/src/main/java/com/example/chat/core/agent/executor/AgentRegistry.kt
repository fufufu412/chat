package com.example.chat.core.agent.executor

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Agent注册中心
 *
 * 管理所有 ToolExecutorAgent（内置 + 动态注册）。
 * 内置 Agent 在构造时自动注册，自定义 Agent 可通过 register() 动态添加。
 */
@Singleton
class AgentRegistry @Inject constructor(
    private val localToolAgent: LocalToolAgent,
    private val mcpToolAgent: McpToolAgent
) {

    companion object {
        private const val TAG = "AgentRegistry"
    }

    // 内置 Agent（构造时自动注册）
    private val builtInAgents = mutableMapOf<String, ToolExecutorAgent>()

    // 动态注册的自定义 Agent
    private val customAgents = mutableMapOf<String, ToolExecutorAgent>()

    init {
        builtInAgents[localToolAgent.id] = localToolAgent
        builtInAgents[mcpToolAgent.id] = mcpToolAgent
        Log.i(TAG, "自动注册内置Agent: ${localToolAgent.id}, ${mcpToolAgent.id}")
    }

    /**
     * 动态注册自定义Agent
     * 供外部调用，运行时可随时添加新Agent
     */
    fun register(agent: ToolExecutorAgent) {
        if (builtInAgents.containsKey(agent.id)) {
            Log.w(TAG, "Agent ID '${agent.id}' 已作为内置Agent存在，无法覆盖")
            return
        }
        customAgents[agent.id] = agent
        Log.i(TAG, "动态注册Agent: ${agent.id} (${agent.name})")
    }

    /**
     * 注销自定义Agent
     * 内置Agent不可注销
     */
    fun unregister(agentId: String) {
        if (builtInAgents.containsKey(agentId)) {
            Log.w(TAG, "内置Agent '${agentId}' 不可注销")
            return
        }
        customAgents.remove(agentId)
        Log.i(TAG, "注销Agent: $agentId")
    }

    /** 获取指定ID的Agent */
    fun getAgent(id: String): ToolExecutorAgent? {
        return builtInAgents[id] ?: customAgents[id]
    }

    /** 获取所有Agent（内置 + 自定义） */
    fun getAllAgents(): List<ToolExecutorAgent> {
        return builtInAgents.values.toList() + customAgents.values.toList()
    }

    /**
     * 根据工具名查找所属Agent
     * 遍历所有Agent的工具定义，找到包含该工具的Agent
     */
    fun findAgentForTool(toolName: String): ToolExecutorAgent? {
        return getAllAgents().firstOrNull { agent ->
            agent.getToolDefinitions().any { it.function.name == toolName }
        }
    }
}
