package com.example.chat.core.agent.skill

import android.util.Log
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.MCPServerConfig
import com.example.chat.core.protocol.MCPTool
import com.google.gson.JsonObject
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

    // 内部锁，保证 refreshMcpSkills 内 "clear + register*N" 对外部 reader 原子可见
    private val refreshLock = Any()

    /**
     * 刷新动态 MCP skill：清除旧的，为每个活跃服务器重新生成
     *
     * 修复历史：之前 @Synchronized 仅保护方法不被并发调用，但方法内部
     * 先 clearDynamic() 再 register*N 次，期间 UI 侧读取会看到"已清空
     * 但未重建"的中间态。现改为在锁内先 build 新 entries 到临时列表，
     * 再一次性 clear + register，避免中间窗口。
     */
    fun refreshMcpSkills() = synchronized(refreshLock) {
        val servers = mcpManager.servers.value.filter {
            it.enabled && it.lastConnectSuccess && it.tools.isNotEmpty()
        }

        // 先 build 新 entries（不触碰任何共享状态，原子窗口内 build 安全）
        val newEntries = servers.map { server ->
            Log.d(TAG, "构建 MCP skill: ${server.name}（${server.tools.size}个工具）")
            buildSkillEntry(server)
        }

        // 一次性 clear + register：持有锁时对外部 reader 而言是原子操作。
        // 关键：仅清除 mcp_ 前缀的动态 skill，避免误伤 SkillGeneratorTool 生成的用户技能。
        agentSkillLoader.clearDynamicWhere { it.startsWith("mcp_") }
        for (entry in newEntries) {
            agentSkillLoader.registerDynamic(entry)
        }

        Log.d(TAG, "MCP skill 刷新完成，共 ${newEntries.size} 个服务器")
    }

    private fun buildSkillEntry(server: MCPServerConfig): SkillEntry {
        // 基类默认工具（如 askUser）由 SkillEntry.BASE_TOOLS + effectiveAllowedTools 统一注入
        val toolNames = server.tools.map { it.name }
        val skillId = "mcp_${server.id}"

        val toolSummaries = server.tools.joinToString("；") { tool ->
            val desc = tool.description.takeIf { it.isNotBlank() }
            if (desc != null) {
                "${tool.name}: $desc"
            } else {
                tool.name
            }
        }

        val metadata = SkillMetadata(
            name = server.name,
            description = "MCP服务 ${server.name}（${toolNames.size}个工具）：$toolSummaries",
            allowedTools = toolNames,
            domain = "mcp",
            priority = 0,
            appendable = false,
            triggerKeywords = toolNames
        )

        Log.d(TAG, "metadata: $metadata")


        val content = buildPromptContent(server)
        return SkillEntry(metadata = metadata, content = content, skillDir = skillId)
    }

    private fun buildPromptContent(server: MCPServerConfig): String {
        return buildString {
            appendLine("# ${server.name} MCP 服务工具指南")
            appendLine()
            appendLine("## 角色定位")
            appendLine()
            appendLine("你是 MCP 服务 **${server.name}** 的执行代理，负责调用该服务提供的工具。")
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
            appendLine()
            appendLine("### 请求用户协助")
            appendLine("- 当缺少调用工具时必要的信息时，使用 `askUser` 工具向用户提问")
            appendLine("- 当工具连续调用失败时，使用 `askUser` 请求用户帮助")
            appendLine("- 每个任务最多请求 3 次，禁止询问密码、支付等敏感信息")
        }.trimEnd()
    }

    /**
     * 提取参数摘要：name(type, 必填/可选): description
     */
    private fun extractParamSummaries(tool: MCPTool): List<String> {
        val schema = tool.inputSchema
        val properties = schema.getAsJsonObject("properties") ?: return emptyList()
        if (properties.size() == 0) return emptyList()

        val required = schema.getAsJsonArray("required")
            ?.map { it.asString }?.toSet() ?: emptySet()

        return properties.entrySet().mapNotNull { (name, element) ->
            val prop = element as? JsonObject ?: return@mapNotNull null
            val type = prop.get("type")?.asString ?: "any"
            val desc = prop.get("description")?.asString ?: ""
            val tag = if (name in required) "必填" else "可选"
            if (desc.isNotEmpty()) "$name($type,$tag):$desc" else "$name($type,$tag)"
        }
    }
}
