package com.example.chat.core.protocol.mcpapps

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.chat.core.protocol.MCPManager
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * MCP Apps JavaScript Interface 桥接类
 *
 * 处理 WebView 与 Kotlin 之间的通信：
 * - 接收 WebView 的 JSON-RPC 请求
 * - 调用 MCP Manager 执行工具
 * - 发送响应回 WebView
 */
class MCPAppsBridge(
    private val mcpManager: MCPManager,
    private val serverId: String,
    private val scope: CoroutineScope,
    private val onResponse: (String) -> Unit,
    private val onOpenLink: (String) -> Unit,
    private val onUIMessage: (String, Map<String, Any?>?) -> Unit
) {
    companion object {
        private const val TAG = "MCPAppsBridge"
    }

    private val gson = Gson()
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * JavaScript 调用的入口方法
     * 从 WebView 接收 JSON-RPC 消息
     */
    @android.webkit.JavascriptInterface
    fun postMessage(json: String) {
        Log.d(TAG, "Received from WebView: $json")
        try {
            val request = gson.fromJson(json, MCPAppsRequest::class.java)
            handleRequest(request)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse request", e)
            sendError(null, -32700, "Parse error: ${e.message}")
        }
    }

    /**
     * JavaScript 调用的日志方法
     */
    @android.webkit.JavascriptInterface
    fun log(message: String) {
        Log.d("MCPApps-WebView", message)
    }

    /**
     * 处理 JSON-RPC 请求
     */
    private fun handleRequest(request: MCPAppsRequest) {
        when (request.method) {
            MCPAppsProtocol.METHOD_APP_READY -> handleAppReady(request)
            MCPAppsProtocol.METHOD_TOOLS_CALL -> handleToolsCall(request)
            MCPAppsProtocol.METHOD_UI_MESSAGE -> handleUIMessage(request)
            MCPAppsProtocol.METHOD_UI_OPEN_LINK -> handleOpenLink(request)
            MCPAppsProtocol.METHOD_NOTIFICATIONS_MESSAGE -> handleNotification(request)
            else -> sendError(request.id, -32601, "Method not found: ${request.method}")
        }
    }

    /**
     * 处理 app/ready 请求
     * 应用初始化完成，准备进行交互
     */
    private fun handleAppReady(request: MCPAppsRequest) {
        Log.d(TAG, "App ready signal received")
        val response = MCPAppsResponse(
            id = request.id,
            result = mapOf("acknowledged" to true)
        )
        sendResponse(response)
    }

    /**
     * 处理 tools/call 请求
     */
    private fun handleToolsCall(request: MCPAppsRequest) {
        val params = request.params ?: run {
            sendError(request.id, -32602, "Invalid params: missing params")
            return
        }

        val toolName = params["name"] as? String ?: run {
            sendError(request.id, -32602, "Invalid params: missing tool name")
            return
        }

        @Suppress("UNCHECKED_CAST")
        val arguments = (params["arguments"] as? Map<String, Any?>) ?: emptyMap()

        scope.launch {
            try {
                val result = mcpManager.invokeTool(serverId, toolName, arguments)

                withContext(Dispatchers.Main) {
                    val response = MCPAppsResponse(
                        id = request.id,
                        result = mapOf(
                            "success" to result.success,
                            "result" to result.result
                        )
                    )
                    sendResponse(response)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    sendError(request.id, -32603, "Internal error: ${e.message}")
                }
            }
        }
    }

    /**
     * 处理 ui/message 请求
     */
    private fun handleUIMessage(request: MCPAppsRequest) {
        val params = request.params ?: run {
            sendError(request.id, -32602, "Invalid params: missing params")
            return
        }

        @Suppress("UNCHECKED_CAST")
        val type = params["type"] as? String ?: "unknown"

        @Suppress("UNCHECKED_CAST")
        val data = params["data"] as? Map<String, Any?>

        onUIMessage(type, data)

        val response = MCPAppsResponse(id = request.id, result = mapOf("received" to true))
        sendResponse(response)
    }

    /**
     * 处理 ui/open-link 请求
     */
    private fun handleOpenLink(request: MCPAppsRequest) {
        val params = request.params ?: run {
            sendError(request.id, -32602, "Invalid params: missing params")
            return
        }

        val url = params["url"] as? String ?: run {
            sendError(request.id, -32602, "Invalid params: missing url")
            return
        }

        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            sendError(request.id, -32602, "Invalid URL: must start with http:// or https://")
            return
        }

        mainHandler.post {
            onOpenLink(url)
        }

        val response = MCPAppsResponse(id = request.id, result = mapOf("opened" to true))
        sendResponse(response)
    }

    /**
     * 处理 notifications/message 请求
     */
    private fun handleNotification(request: MCPAppsRequest) {
        val params = request.params ?: return

        @Suppress("UNCHECKED_CAST")
        val message = params["message"] as? String ?: "Unknown notification"

        Log.d(TAG, "Notification: $message")
    }

    /**
     * 发送成功响应到 WebView
     */
    private fun sendResponse(response: MCPAppsResponse) {
        val json = response.toJson(gson)
        mainHandler.post {
            onResponse(json)
        }
    }

    /**
     * 发送错误响应到 WebView
     */
    private fun sendError(id: String?, code: Int, message: String) {
        val response = MCPAppsResponse(
            id = id,
            error = MCPAppsError(code, message)
        )
        sendResponse(response)
    }

    /**
     * 发送工具输入通知到 WebView
     */
    fun notifyToolInput(toolName: String, arguments: Map<String, Any?>) {
        val notification = mapOf(
            "jsonrpc" to "2.0",
            "method" to MCPAppsProtocol.METHOD_UI_TOOL_INPUT,
            "params" to mapOf(
                "toolName" to toolName,
                "arguments" to arguments
            )
        )
        onResponse(gson.toJson(notification))
    }

    /**
     * 发送工具结果通知到 WebView
     */
    fun notifyToolResult(toolName: String, result: Any?, error: String?) {
        val notification = mapOf(
            "jsonrpc" to "2.0",
            "method" to MCPAppsProtocol.METHOD_UI_TOOL_RESULT,
            "params" to mapOf(
                "toolName" to toolName,
                "result" to result,
                "error" to error
            )
        )
        onResponse(gson.toJson(notification))
    }

    /**
     * 发送资源销毁通知到 WebView
     */
    fun notifyResourceTeardown() {
        val notification = mapOf(
            "jsonrpc" to "2.0",
            "method" to MCPAppsProtocol.METHOD_UI_RESOURCE_TEARDOWN
        )
        onResponse(gson.toJson(notification))
    }
}
