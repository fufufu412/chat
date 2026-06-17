package com.example.chat.core.protocol

import com.google.gson.JsonObject
import com.google.gson.annotations.SerializedName
import java.util.UUID

/**
 * MCP Server configuration for storage
 */
data class MCPServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val url: String,
    val transportType: TransportType = TransportType.HTTP_STREAMABLE,
    val authToken: String? = null,  // Bearer token for authentication
    val enabled: Boolean = true,
    val tools: List<MCPTool> = emptyList(),

    // 连接状态字段
    val lastConnectSuccess: Boolean = true,  // 上次连接是否成功
    val lastConnectTime: Long? = null,        // 上次连接时间戳

    // 服务器能力声明
    val capabilities: ServerCapabilities? = null,

    // FIX-1: 记录与服务端协商后的实际协议版本（initialize 响应中 result.protocolVersion）
    // 与 protocolVersion 扩展属性的区别：后者是客户端声明的"期望版本"，
    // 此字段是服务端确认使用的版本，握手成功后更新，后续请求头以此为准。
    val negotiatedProtocolVersion: String? = null
)

/**
 * Transport type for MCP server connection
 */
enum class TransportType {
    /** Streamable HTTP transport (MCP spec 2025-03-26 / 2025-11-25) */
    HTTP_STREAMABLE,
    /** Legacy HTTP+SSE transport (MCP spec 2024-11-05) */
    HTTP_SSE,
    /** Standard input/output transport (for local subprocess) */
    STDIO
}

/**
 * MCP Tool with enabled state
 */
data class MCPToolWithEnabled(
    val tool: MCPTool,
    val enabled: Boolean = true
)

/**
 * MCP Request
 */
data class MCPRequest(
    @SerializedName("jsonrpc") val jsonrpc: String = "2.0",
    @SerializedName("id") val id: String?,
    @SerializedName("method") val method: String,
    @SerializedName("params") val params: JsonObject?
)

/**
 * MCP Response
 */
data class MCPResponse(
    @SerializedName("jsonrpc") val jsonrpc: String = "2.0",
    @SerializedName("id") val id: String?,
    @SerializedName("method") val method: String? = null,
    @SerializedName("params") val params: JsonObject? = null,
    @SerializedName("result") val result: JsonObject?,
    @SerializedName("error") val error: MCPError?
)

/**
 * MCP Error
 */
data class MCPError(
    @SerializedName("code") val code: Int,
    @SerializedName("message") val message: String,
    @SerializedName("data") val data: JsonObject?
)

/**
 * MCP Tool definition
 */
data class MCPTool(
    val id: String,
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val outputSchema: JsonObject,
    val meta: ToolMeta? = null  // MCP Apps UI 引用
)

/**
 * Connection state
 */
sealed class ConnectionState {
    data object Disconnected : ConnectionState()
    data object Connecting : ConnectionState()
    data object Connected : ConnectionState()
    data class Error(val message: String) : ConnectionState()
}

/**
 * Connection result
 */
data class ConnectionResult(
    val success: Boolean,
    val message: String
)

/**
 * Invoke result
 */
data class InvokeResult(
    val success: Boolean,
    val result: JsonObject?,
    val error: String?,
    // FIX-2: 透传 structuredContent（2025-11-25 新增字段），
    // 与 result 里的 content[] 并列，供调用方直接使用结构化数据
    val structuredContent: JsonObject? = null
)

/**
 * Result of fetching tools from MCP server
 */
data class ToolFetchResult(
    val success: Boolean,
    val message: String?,
    val toolCount: Int
)

/**
 * 连接测试结果
 */
data class ConnectionTestResult(
    val success: Boolean,
    val message: String?,
    // FIX-1: 返回协商到的协议版本，供调用方记录
    val negotiatedVersion: String? = null
)

/**
 * Tool metadata for MCP Apps
 */
data class ToolMeta(
    val ui: UIReference? = null
)

/**
 * UI resource reference in tool definition
 */
data class UIReference(
    val resourceUri: String  // ui://server-id/resource-id
)

/**
 * UI Resource content from MCP server
 */
data class UIResource(
    val uri: String,
    val mimeType: String,  // "text/html;profile=mcp-app"
    val text: String? = null,  // HTML content (if encoding is text)
    val blob: String? = null   // Base64 encoded content (if encoding is base64)
)

/**
 * Server capabilities from initialize response
 */
data class ServerCapabilities(
    val tools: ToolsCapability? = null,
    val resources: ResourcesCapability? = null,
    val prompts: PromptsCapability? = null,
    val logging: LoggingCapability? = null
)

/**
 * Tools capability
 */
data class ToolsCapability(
    val listChanged: Boolean = false
)

/**
 * Resources capability
 */
data class ResourcesCapability(
    val subscribe: Boolean = false,
    val listChanged: Boolean = false
)

/**
 * Prompts capability
 */
data class PromptsCapability(
    val listChanged: Boolean = false
)

/**
 * Logging capability
 */
class LoggingCapability(
    // No specific fields for logging capability
)

/**
 * 根据传输类型返回客户端声明的 MCP 协议版本号（握手请求时使用）
 * 握手成功后应以服务端协商结果（negotiatedProtocolVersion）为准
 */
val MCPServerConfig.protocolVersion: String
    get() = when (transportType) {
        TransportType.HTTP_STREAMABLE -> "2025-03-26"
        TransportType.HTTP_SSE -> "2024-11-05"
        TransportType.STDIO -> "2025-03-26"
    }

/**
 * 返回握手后应在请求头中使用的协议版本：
 * 优先使用服务端协商版本，回退到客户端声明版本
 */
val MCPServerConfig.effectiveProtocolVersion: String
    get() = negotiatedProtocolVersion ?: protocolVersion
