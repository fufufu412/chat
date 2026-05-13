package com.example.chat.core.protocol.mcpapps

import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * MCP Apps JSON-RPC 消息定义
 *
 * 通信协议：
 * - Guest -> Host: app/ready, tools/call, ui/message, ui/open-link, notifications/message
 * - Host -> Guest: ui/notifications/tool-input, ui/notifications/tool-result, ui/resource-teardown
 */
object MCPAppsProtocol {

    // ============ Guest -> Host 方法 ============

    const val METHOD_APP_READY = "app/ready"  // 应用初始化完成，准备交互
    const val METHOD_TOOLS_CALL = "tools/call"
    const val METHOD_UI_MESSAGE = "ui/message"
    const val METHOD_UI_OPEN_LINK = "ui/open-link"
    const val METHOD_NOTIFICATIONS_MESSAGE = "notifications/message"

    // ============ Host -> Guest 方法 ============

    const val METHOD_UI_TOOL_INPUT = "ui/notifications/tool-input"
    const val METHOD_UI_TOOL_RESULT = "ui/notifications/tool-result"
    const val METHOD_UI_RESOURCE_TEARDOWN = "ui/resource-teardown"
}

/**
 * MCP Apps JSON-RPC 请求
 */
data class MCPAppsRequest(
    val jsonrpc: String = "2.0",
    val id: String? = null,
    val method: String,
    val params: Map<String, Any?>? = null
) {
    fun toJson(gson: Gson): String = gson.toJson(this)
}

/**
 * MCP Apps JSON-RPC 响应
 */
data class MCPAppsResponse(
    val jsonrpc: String = "2.0",
    val id: String? = null,
    val result: Any? = null,
    val error: MCPAppsError? = null
) {
    fun toJson(gson: Gson): String = gson.toJson(this)
}

/**
 * MCP Apps 错误
 */
data class MCPAppsError(
    val code: Int,
    val message: String,
    val data: Any? = null
)
