package com.example.chat.core.agent.skill

import android.util.Log
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.MCPServerConfig
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 为每个已连接的 MCP 服务器动态生成独立的 SkillEntry
 *
 * 替代静态 mcp_agent.md，实现按服务器粒度的 skill 路由。
 * 在 OrchestratorAgent 每次编排前调用 refreshMcpSkills()，
 * 确保 skill 列表与当前 MCP 服务器状态同步。
 */
@Singleton
class McpSkillGenerator @Inject constructor(
    private val mcpManager: MCPManager,
    private val agentSkillLoader: AgentSkillLoader
) {
    companion object {
        private const val TAG = "McpSkillGenerator"
    }

    /**
     * 刷新动态 MCP skill：清除旧的，为每个活跃服务器重新生成
     */
    @Synchronized
    fun refreshMcpSkills() {
        agentSkillLoader.clearDynamic()

        val servers = mcpManager.servers.value.filter {
            it.enabled && it.lastConnectSuccess && it.tools.isNotEmpty()
        }

        for (server in servers) {
            val entry = buildSkillEntry(server)
            agentSkillLoader.registerDynamic(entry)
            Log.d(TAG, "注册动态 MCP skill: ${entry.metadata.id}（${server.tools.size}个工具）")
        }

        Log.d(TAG, "MCP skill 刷新完成，共 ${servers.size} 个服务器")
    }

    private fun buildSkillEntry(server: MCPServerConfig): SkillEntry {
        val toolNames = server.tools.map { it.name }
        val toolNameStr = toolNames.joinToString("、")
        val skillId = "mcp_${server.id}"

        val metadata = SkillMetadata(
            id = skillId,
            name = server.name,
            domain = "mcp",
            triggerKeywords = toolNames,
            priority = 0,
            appendable = false,
            capabilitySummary = "MCP服务 ${server.name}（${toolNames.size}个工具）：$toolNameStr",
            toolNames = toolNames
        )

        val content = buildPromptContent(server)
        return SkillEntry(metadata, content)
    }

    private fun buildPromptContent(server: MCPServerConfig): String {
        return buildString {
            appendLine("# ${server.name} MCP 服务工具指南")
            appendLine()
            appendLine("## 角色定位")
            appendLine()
            appendLine("你是 MCP 服务 **${server.name}** 的执行代理，负责调用该服务提供的工具。")
            appendLine()
            appendLine("## 可用工具概览")
            appendLine()
            for (tool in server.tools) {
                appendLine("- **${tool.name}**：${tool.description}")
            }
            appendLine()
            appendLine("## 执行规范")
            appendLine()
            appendLine("### 调用流程")
            appendLine("1. 根据任务需求选择合适的工具")
            appendLine("2. 严格按照工具定义的参数 schema 构造参数")
            appendLine("3. 参数类型必须与定义一致（string、number、boolean 等）")
            appendLine("4. 必填参数不可遗漏")
            appendLine()
            appendLine("### 错误处理")
            appendLine("- 服务不可用时，明确告知用户服务连接失败")
            appendLine("- 工具调用失败时，传递原始错误信息")
            appendLine("- 执行超时时，提示用户稍后重试")
            appendLine()
            appendLine("### 安全约束")
            appendLine("- 不要传递用户未明确提供的敏感信息")
            appendLine("- 如果工具操作具有破坏性（如删除数据），应在 thought 中说明风险")
            appendLine("- 遵循最小权限原则，只传递工具所需的必要参数")
        }.trimEnd()
    }
}
