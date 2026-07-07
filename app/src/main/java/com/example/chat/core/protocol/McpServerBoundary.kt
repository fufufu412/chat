package com.example.chat.core.protocol

/**
 * 阶段 4 Layer 2：MCP Server 抽象接口
 *
 * 设计目的：
 * - 让 LocalMCPServer 与未来 RemoteMCPServer 共用同一份接口
 * - MCPManager 依赖此接口而非具体实现（解耦）
 * - 未来进程化时：可让 LocalMCPServer 独立进程，IPC 层复用此接口
 *
 * 当前实现：
 * - LocalMCPServer：进程内（通过 LocalToolCenter 直接调用）
 * - 未来 RemoteMCPServer：远程（通过 HTTP/SSE/stdio 传输）
 *
 * 协议一致性保证：
 * - 所有实现必须支持同样的 JSON-RPC 风格方法（invokeTool / readResource / getToolDefinitions）
 * - serverId 唯一性由 MCPManager 注册时保证
 * - 工具元数据 schema 与远程 MCP server 一致（MCPTool 数据类）
 *
 * 后续扩展点（Layer 5+）：
 * - 添加 `suspend fun listResources(): List<UIResource>`：让 MCPManager 支持动态发现资源
 * - 添加 `suspend fun subscribe(uri: String, callback: (UIResource) -> Unit)`：支持资源订阅
 */
interface McpServerBoundary {

    /** MCP server 唯一标识（注册到 MCPManager 的 key） */
    val serverId: String

    /** MCP server 显示名（用户在 UI 中可见） */
    val name: String

    /**
     * 返回所有注册工具的定义
     *
     * 用于 MCPManager 注册到 availableTools 列表。LLM 通过 tools/list 看到这些工具。
     * 元数据来源：LocalMCPServer 从 @ToolMethod 注解读取，RemoteMcpServer 从远端 JSON-RPC 响应读取。
     */
    fun getToolDefinitions(): List<MCPTool>

    /**
     * MCP resources/read 实现
     *
     * 解析 ui://server-id/resource-id 形式的 URI，返回 HTML 资源（mcp-app 渲染面板）。
     * LocalMCPServer 从 assets 读取；RemoteMcpServer 从 HTTP fetch。
     */
    suspend fun readResource(uri: String): UIResource?

    /**
     * MCP tools/call 实现
     *
     * @return InvokeResult（success + result 或 success=false + error）
     * 错误处理：所有异常捕获为 ToolResult.Error 包装返回，不向上抛
     */
    suspend fun invokeTool(toolName: String, arguments: Map<String, Any?>): InvokeResult
}
