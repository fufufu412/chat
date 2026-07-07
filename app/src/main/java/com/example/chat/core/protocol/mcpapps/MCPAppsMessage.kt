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

    // SDK 标准方法
    const val METHOD_UI_INITIALIZE = "ui/initialize"  // UI 初始化
    const val METHOD_TOOLS_CALL = "tools/call"
    const val METHOD_UI_MESSAGE = "ui/message"
    const val METHOD_UI_OPEN_LINK = "ui/open-link"
    const val METHOD_UI_REQUEST_DISPLAY_MODE = "ui/request-display-mode"  // 请求显示模式
    const val METHOD_UI_DOWNLOAD_FILE = "ui/download-file"  // 下载文件
    const val METHOD_UI_UPDATE_MODEL_CONTEXT = "ui/update-model-context"  // 更新模型上下文
    const val METHOD_NOTIFICATIONS_MESSAGE = "notifications/message"

    // SDK 通知方法（Guest -> Host，无需响应）
    const val METHOD_UI_NOTIFICATIONS_INITIALIZED = "ui/notifications/initialized"  // UI 初始化完成通知
    const val METHOD_UI_NOTIFICATIONS_SIZE_CHANGED = "ui/notifications/size-changed"  // 尺寸变化通知
    const val METHOD_UI_NOTIFICATIONS_SANDBOX_READY = "ui/notifications/sandbox-resource-ready"  // 沙箱就绪通知
    const val METHOD_UI_NOTIFICATIONS_TOOL_RESULT = "ui/notifications/tool-result"  // App 处理 tool-result 后的确认通知

    // 兼容旧方法名
    const val METHOD_APP_READY = "app/ready"  // 应用初始化完成，准备交互（已废弃，保留兼容）

    // 阶段 6 Layer 5: capability 刷新（Guest → Host，需要响应）
    // HTML 端在检测到 capability 即将过期时调用，Host 返回新 token
    const val METHOD_UI_REFRESH_CAPABILITY = "ui/refresh-capability"

    // ============ Host -> Guest 方法 ============

    const val METHOD_UI_TOOL_INPUT = "ui/notifications/tool-input"
    // Host 推送工具结果给 Guest（SDK 期望的方法名）
    const val METHOD_UI_TOOL_RESULT = "ui/notifications/tool-result"
    const val METHOD_UI_RESOURCE_TEARDOWN = "ui/resource-teardown"
    const val METHOD_UI_INITIALIZED = "ui/notifications/initialized"  // UI 初始化完成通知
    const val METHOD_UI_HOST_CONTEXT_CHANGED = "ui/notifications/host-context-changed"  // Host 上下文变化
    // Host 在 WebView 加载完成后推送：携带 instance 关联的 sessionId 等上下文
    // 供 ClaudeCodeTool 之类的本地工具用——HTML 端拿到后调 pollClaudeStream({sessionId})
    const val METHOD_UI_INSTANCE_CONTEXT = "ui/notifications/instance-context"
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

/**
 * MCP Apps JSON-RPC 错误码
 *
 * 参考 JSON-RPC 2.0 错误码区间规划：
 * - -32768 .. -32000：服务端预定义错误（保留）
 * - -32600 .. -32699：JSON-RPC 标准错误（parse/invalid/method-not-found/internal）
 * - -32429：rate limit（MCP Apps 扩展）
 * - -32400 .. -32499：Phase 1 A-2 capability 校验失败专用
 */
object MCPAppsErrorCode {
    /** Method 不在 capability 允许的 JSON-RPC method 白名单中 */
    const val METHOD_NOT_ALLOWED = -32401

    /** Tool 不在 capability 允许的本地 tool 白名单中（allowedTools 非 null 时） */
    const val TOOL_NOT_ALLOWED = -32402

    /** Capability 不存在或已过期（token 无效 / TTL 超出） */
    const val CAPABILITY_EXPIRED = -32403
}
