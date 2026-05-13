# MCP Apps 集成实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在 Android 聊天应用中集成 MCP Apps 协议，支持渲染 `ui://` 格式的交互式 UI 资源，实现 UI 与 MCP Server 的直接通信以避免 LLM 延迟。

**Architecture:** 采用 WebView 作为 UI 渲染容器，通过 JavaScript Interface 实现 Kotlin 与 JavaScript 双向通信。MCPManager 扩展支持 `resources/read` 方法获取 UI 资源，新增 MCPAppsRenderer 负责渲染管理，MCPAppsBridge 处理 JSON-RPC 消息路由。

**Tech Stack:** Android WebView, JavaScript Interface, JSON-RPC 2.0, Kotlin Coroutines, Gson

---

## 文件结构

```
app/src/main/java/com/example/chat/
├── core/protocol/
│   ├── MCPModels.kt              # [修改] 添加 ToolMeta, UIReference 数据类
│   ├── MCPManager.kt             # [修改] 添加 fetchUIResource 方法
│   └── mcpapps/
│       ├── MCPAppsRenderer.kt    # [新建] WebView 渲染管理器
│       ├── MCPAppsBridge.kt      # [新建] JavaScript Interface 桥接类
│       ├── MCPAppsMessage.kt     # [新建] JSON-RPC 消息定义
│       └── MCPAppsConfig.kt      # [新建] WebView 配置与安全策略
├── ui/chat/
│   ├── ChatActivity.kt           # [修改] 集成 MCPAppsRenderer
│   ├── ChatUiState.kt            # [修改] 添加 MCP App 状态
│   └── adapter/
│       └── ChatMessageAdapter.kt # [修改] 添加 MCP_APP 消息类型
└── res/
    ├── layout/
    │   ├── item_message_mcp_app.xml  # [新建] MCP App 消息布局
    │   └── dialog_mcp_app_fullscreen.xml # [新建] 全屏 MCP App 对话框
    └── values/
        └── attrs_mcp_apps.xml     # [新建] 自定义属性（可选）
```

---

## Task 1: 扩展 MCP 数据模型

**Files:**
- Modify: `D:\APP\chat\app\src\main\java\com\example\chat\core\protocol\MCPModels.kt`

- [ ] **Step 1: 添加 ToolMeta 和 UIReference 数据类**

在 `MCPModels.kt` 文件末尾添加以下数据类：

```kotlin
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
 * MCP Apps message types for JSON-RPC communication
 */
data class MCPAppsMessage(
    val jsonrpc: String = "2.0",
    val id: String? = null,
    val method: String? = null,
    val params: Map<String, Any?>? = null,
    val result: Any? = null,
    val error: MCPError? = null
)
```

- [ ] **Step 2: 修改 MCPTool 数据类添加 meta 字段**

将现有的 `MCPTool` 数据类修改为：

```kotlin
/**
 * MCP Tool definition
 */
data class MCPTool(
    val id: String,
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val outputSchema: JsonObject,
    val meta: ToolMeta? = null  // 新增：MCP Apps UI 引用
)
```

- [ ] **Step 3: 更新 listToolsWithPagination 解析逻辑**

在 `MCPManager.kt` 的 `listToolsWithPagination` 方法中，修改工具解析逻辑以包含 `_meta` 字段：

```kotlin
// 在 listToolsWithPagination 方法中，修改 MCPTool 构造部分
toolsArray?.forEach { element ->
    try {
        val obj = element.asJsonObject
        val metaObj = obj.getAsJsonObject("_meta")
        val toolMeta = if (metaObj != null) {
            val uiObj = metaObj.getAsJsonObject("ui")
            if (uiObj != null && uiObj.has("resourceUri")) {
                ToolMeta(UIReference(uiObj.get("resourceUri").asString))
            } else null
        } else null

        allTools.add(MCPTool(
            id = obj.get("name")?.asString ?: generateId(),
            name = obj.get("name")?.asString ?: "",
            description = obj.get("description")?.asString ?: "",
            inputSchema = obj.getAsJsonObject("inputSchema") ?: JsonObject(),
            outputSchema = obj.getAsJsonObject("outputSchema") ?: JsonObject(),
            meta = toolMeta
        ))
    } catch (e: Exception) {
        // Skip malformed tool
    }
}
```

- [ ] **Step 4: 提交数据模型扩展**

```bash
git add app/src/main/java/com/example/chat/core/protocol/MCPModels.kt
git commit -m "feat(mcp-apps): add ToolMeta and UIReference data models"
```

---

## Task 2: 扩展 MCPManager 支持 UI 资源获取

**Files:**
- Modify: `D:\APP\chat\app\src\main\java\com\example\chat\core\protocol\MCPManager.kt`

- [ ] **Step 1: 添加 fetchUIResource 方法**

在 `MCPManager.kt` 中添加以下方法：

```kotlin
/**
 * Fetch UI resource from MCP server
 * @param serverId MCP server ID
 * @param uri UI resource URI (e.g., ui://server-id/resource-id)
 * @return UIResource or null if failed
 */
suspend fun fetchUIResource(serverId: String, uri: String): UIResource? {
    val transport = transports[serverId] ?: return null

    return withContext(Dispatchers.IO) {
        try {
            val request = MCPRequest(
                jsonrpc = "2.0",
                id = generateId(),
                method = "resources/read",
                params = JsonObject().apply {
                    addProperty("uri", uri)
                }
            )

            val response = sendRequest(transport, request)
            val body = response.bodyAsText()

            if (body.isBlank()) return@withContext null

            val jsonBody = parseSSEJSON(body)
            val mcpResponse = gson.fromJson(jsonBody, MCPResponse::class.java)

            if (mcpResponse.error != null) {
                android.util.Log.e("MCPManager", "fetchUIResource error: ${mcpResponse.error.message}")
                return@withContext null
            }

            // Parse UIResource from result
            val result = mcpResponse.result ?: return@withContext null
            val contents = result.getAsJsonArray("contents") ?: return@withContext null

            if (contents.size() == 0) return@withContext null

            val contentObj = contents[0].asJsonObject
            UIResource(
                uri = contentObj.get("uri")?.asString ?: uri,
                mimeType = contentObj.get("mimeType")?.asString ?: "",
                text = contentObj.get("text")?.asString,
                blob = contentObj.get("blob")?.asString
            )
        } catch (e: Exception) {
            android.util.Log.e("MCPManager", "fetchUIResource failed", e)
            null
        }
    }
}

/**
 * Get server ID by tool name
 * @param toolName Tool name
 * @return Server ID or null if not found
 */
fun getServerIdByToolName(toolName: String): String? {
    return _servers.value.find { server ->
        server.tools.any { it.name == toolName }
    }?.id
}

/**
 * Get MCPTool by name
 * @param toolName Tool name
 * @return MCPTool or null if not found
 */
fun getToolByName(toolName: String): MCPTool? {
    return _servers.value.flatMap { it.tools }.find { it.name == toolName }
}
```

- [ ] **Step 2: 提交 MCPManager 扩展**

```bash
git add app/src/main/java/com/example/chat/core/protocol/MCPManager.kt
git commit -m "feat(mcp-apps): add fetchUIResource method to MCPManager"
```

---

## Task 3: 创建 MCP Apps 消息定义

**Files:**
- Create: `D:\APP\chat\app\src\main\java\com\example\chat\core\protocol\mcpapps\MCPAppsMessage.kt`

- [ ] **Step 1: 创建 MCPAppsMessage.kt 文件**

```kotlin
package com.example.chat.core.protocol.mcpapps

import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * MCP Apps JSON-RPC 消息定义
 *
 * 通信协议：
 * - Guest -> Host: tools/call, ui/message, ui/open-link, notifications/message
 * - Host -> Guest: ui/notifications/tool-input, ui/notifications/tool-result, ui/resource-teardown
 */
object MCPAppsProtocol {

    // ============ Guest -> Host 方法 ============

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

/**
 * tools/call 请求参数
 */
data class ToolsCallParams(
    val name: String,
    val arguments: Map<String, Any?>
)

/**
 * tools/call 响应结果
 */
data class ToolsCallResult(
    val content: List<ContentBlock>,
    val isError: Boolean = false
)

/**
 * 内容块（文本或资源）
 */
sealed class ContentBlock {
    data class Text(val text: String) : ContentBlock()
    data class Resource(
        val resource: ResourceContent
    ) : ContentBlock()
}

/**
 * 资源内容
 */
data class ResourceContent(
    val uri: String,
    val mimeType: String,
    val text: String? = null,
    val blob: String? = null
)

/**
 * ui/open-link 请求参数
 */
data class OpenLinkParams(
    val url: String
)

/**
 * ui/message 请求参数（自定义消息）
 */
data class UIMessageParams(
    val type: String,
    val data: Map<String, Any?>?
)

/**
 * 解析 JSON-RPC 消息
 */
fun parseMCPAppsMessage(gson: Gson, json: String): MCPAppsRequest? {
    return try {
        gson.fromJson(json, MCPAppsRequest::class.java)
    } catch (e: Exception) {
        null
    }
}
```

- [ ] **Step 2: 提交消息定义**

```bash
git add app/src/main/java/com/example/chat/core/protocol/mcpapps/MCPAppsMessage.kt
git commit -m "feat(mcp-apps): add JSON-RPC message definitions"
```

---

## Task 4: 创建 WebView 配置与安全策略

**Files:**
- Create: `D:\APP\chat\app\src\main\java\com\example\chat\core\protocol\mcpapps\MCPAppsConfig.kt`

- [ ] **Step 1: 创建 MCPAppsConfig.kt 文件**

```kotlin
package com.example.chat.core.protocol.mcpapps

import android.webkit.WebSettings
import android.webkit.WebView

/**
 * MCP Apps WebView 配置与安全策略
 */
object MCPAppsConfig {

    /**
     * 配置 WebView 安全设置
     * - 禁用 JavaScript 自动打开窗口
     * - 禁用文件访问
     * - 启用 DOM Storage
     * - 设置安全 CSP
     */
    fun configureWebView(webView: WebView) {
        webView.settings.apply {
            // 基础设置
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true

            // 安全设置
            allowFileAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            allowContentAccess = false

            // 禁用自动打开窗口
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)

            // 缓存设置
            cacheMode = WebSettings.LOAD_NO_CACHE

            // 混合内容模式（如果需要加载 http 资源）
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

            // User Agent
            userAgentString = "MCP-Apps-Android/1.0"
        }

        // 设置初始缩放
        webView.setInitialScale(100)
    }

    /**
     * 生成 CSP (Content Security Policy) meta 标签
     * 用于注入到 HTML 中
     */
    fun generateCSPTag(): String {
        return """
            <meta http-equiv="Content-Security-Policy" content="
                default-src 'self' 'unsafe-inline' 'unsafe-eval';
                img-src 'self' data: blob: https:;
                connect-src 'self' https:;
                font-src 'self' data:;
                style-src 'self' 'unsafe-inline';
                script-src 'self' 'unsafe-inline' 'unsafe-eval';
            ">
        """.trimIndent()
    }

    /**
     * 注入 MCP Apps 运行时脚本
     * 提供 postMessage 封装和 MCP Apps API
     */
    fun generateRuntimeScript(): String {
        return """
            (function() {
                // MCP Apps Runtime
                window.MCPApps = {
                    // 发送工具调用请求
                    callTool: function(toolName, args) {
                        return new Promise((resolve, reject) => {
                            const id = 'req-' + Date.now() + '-' + Math.random().toString(36).substr(2, 9);
                            const callback = function(event) {
                                if (event.data && event.data.id === id) {
                                    window.removeEventListener('message', callback);
                                    if (event.data.error) {
                                        reject(new Error(event.data.error.message));
                                    } else {
                                        resolve(event.data.result);
                                    }
                                }
                            };
                            window.addEventListener('message', callback);
                            window.MCPAppsHost.postMessage(JSON.stringify({
                                jsonrpc: '2.0',
                                id: id,
                                method: 'tools/call',
                                params: { name: toolName, arguments: args }
                            }));
                            // 超时处理
                            setTimeout(function() {
                                window.removeEventListener('message', callback);
                                reject(new Error('Tool call timeout'));
                            }, 30000);
                        });
                    },

                    // 发送自定义消息
                    sendMessage: function(type, data) {
                        window.MCPAppsHost.postMessage(JSON.stringify({
                            jsonrpc: '2.0',
                            method: 'ui/message',
                            params: { type: type, data: data }
                        }));
                    },

                    // 打开外部链接
                    openLink: function(url) {
                        window.MCPAppsHost.postMessage(JSON.stringify({
                            jsonrpc: '2.0',
                            method: 'ui/open-link',
                            params: { url: url }
                        }));
                    },

                    // 日志输出（调试用）
                    log: function(message) {
                        window.MCPAppsHost.log(message);
                    }
                };

                // 兼容原始 postMessage 方式
                window.mcpPostMessage = function(message) {
                    window.MCPAppsHost.postMessage(JSON.stringify(message));
                };
            })();
        """
    }

    /**
     * 包装 HTML 内容
     * 注入 CSP 和运行时脚本
     */
    fun wrapHTMLContent(html: String, baseUrl: String = "about:blank"): String {
        val cspTag = generateCSPTag()
        val runtimeScript = generateRuntimeScript()

        // 检查是否已有 <head> 标签
        return if (html.contains("<head>", ignoreCase = true)) {
            html.replace(
                Regex("<head>", RegexOption.IGNORE_CASE),
                "<head>$cspTag\n<script>$runtimeScript</script>"
            )
        } else if (html.contains("<html>", ignoreCase = true)) {
            html.replace(
                Regex("<html>", RegexOption.IGNORE_CASE),
                "<html><head>$cspTag\n<script>$runtimeScript</script></head>"
            )
        } else {
            // 纯 HTML 片段，包装为完整文档
            """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
                $cspTag
                <script>$runtimeScript</script>
                <style>
                    * { box-sizing: border-box; }
                    body { margin: 0; padding: 0; font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; }
                </style>
            </head>
            <body>
                $html
            </body>
            </html>
            """.trimIndent()
        }
    }
}
```

- [ ] **Step 2: 提交配置文件**

```bash
git add app/src/main/java/com/example/chat/core/protocol/mcpapps/MCPAppsConfig.kt
git commit -m "feat(mcp-apps): add WebView security configuration"
```

---

## Task 5: 创建 JavaScript Interface 桥接类

**Files:**
- Create: `D:\APP\chat\app\src\main\java\com\example\chat\core\protocol\mcpapps\MCPAppsBridge.kt`

- [ ] **Step 1: 创建 MCPAppsBridge.kt 文件**

```kotlin
package com.example.chat.core.protocol.mcpapps

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import com.example.chat.core.protocol.MCPManager
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * MCP Apps JavaScript Interface 桥接类
 *
 * 负责处理 WebView 内 JavaScript 与 Kotlin 之间的通信
 * 通过 @JavascriptInterface 注解暴露方法给 JavaScript 调用
 */
class MCPAppsBridge(
    private val mcpManager: MCPManager,
    private val serverId: String,
    private val onResponse: (String) -> Unit,
    private val onOpenLink: (String) -> Unit,
    private val onUIMessage: (String, Map<String, Any?>?) -> Unit = { _, _ -> }
) {
    private val gson = Gson()
    private val scope = CoroutineScope(Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    companion object {
        private const val TAG = "MCPAppsBridge"
    }

    /**
     * JavaScript 调用入口
     * 接收 JSON-RPC 格式的消息并分发处理
     */
    @JavascriptInterface
    fun postMessage(json: String) {
        Log.d(TAG, "Received message from WebView: ${json.take(200)}")

        val request = parseMCPAppsMessage(gson, json)
        if (request == null) {
            sendError(null, -32700, "Parse error: invalid JSON")
            return
        }

        when (request.method) {
            MCPAppsProtocol.METHOD_TOOLS_CALL -> handleToolsCall(request)
            MCPAppsProtocol.METHOD_UI_MESSAGE -> handleUIMessage(request)
            MCPAppsProtocol.METHOD_UI_OPEN_LINK -> handleOpenLink(request)
            MCPAppsProtocol.METHOD_NOTIFICATIONS_MESSAGE -> handleNotification(request)
            else -> sendError(request.id, -32601, "Method not found: ${request.method}")
        }
    }

    /**
     * 日志输出（调试用）
     */
    @JavascriptInterface
    fun log(message: String) {
        Log.d("MCPApps-WebView", message)
    }

    /**
     * 处理 tools/call 请求
     */
    private fun handleToolsCall(request: MCPAppsRequest) {
        val params = request.params ?: run {
            sendError(request.id, -32602, "Invalid params: missing params")
            return
        }

        @Suppress("UNCHECKED_CAST")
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
                    if (result.success) {
                        val response = MCPAppsResponse(
                            id = request.id,
                            result = mapOf(
                                "content" to listOf(
                                    mapOf("type" to "text", "text" to result.result?.toString() ?: "")
                                )
                            )
                        )
                        sendResponse(response)
                    } else {
                        sendError(request.id, -32000, result.error ?: "Tool call failed")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Tool call failed", e)
                withContext(Dispatchers.Main) {
                    sendError(request.id, -32000, e.message ?: "Unknown error")
                }
            }
        }
    }

    /**
     * 处理 ui/message 请求（自定义消息）
     */
    private fun handleUIMessage(request: MCPAppsRequest) {
        val params = request.params ?: return

        @Suppress("UNCHECKED_CAST")
        val type = params["type"] as? String ?: "unknown"

        @Suppress("UNCHECKED_CAST")
        val data = params["data"] as? Map<String, Any?>

        onUIMessage(type, data)

        // 发送确认响应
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

        // 验证 URL 格式
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            sendError(request.id, -32602, "Invalid URL: must start with http:// or https://")
            return
        }

        mainHandler.post {
            onOpenLink(url)
        }

        // 发送确认响应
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

        // 通知消息不需要响应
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
     * 用于实时更新工具参数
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
```

- [ ] **Step 2: 提交桥接类**

```bash
git add app/src/main/java/com/example/chat/core/protocol/mcpapps/MCPAppsBridge.kt
git commit -m "feat(mcp-apps): add JavaScript interface bridge"
```

---

## Task 6: 创建 MCP Apps 渲染管理器（含内存优化）

**Files:**
- Create: `D:\APP\chat\app\src\main\java\com\example\chat\core\protocol\mcpapps\MCPAppsRenderer.kt`

### 内存优化策略说明

WebView 内存占用较高（单个约 50-80 MB），需要主动管理：

| 策略 | 说明 |
|------|------|
| 限制数量 | 最多同时存在 2 个活跃 WebView |
| 延迟加载 | 只在可见时加载内容 |
| 主动释放 | 内存压力时释放非可见 WebView |
| 池化复用 | 全屏对话框关闭后 WebView 可复用 |

- [ ] **Step 1: 创建 MCPAppsRenderer.kt 文件（含内存优化）**

```kotlin
package com.example.chat.core.protocol.mcpapps

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.example.chat.core.protocol.MCPManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * MCP Apps 渲染管理器
 *
 * 负责：
 * 1. 管理 WebView 生命周期（含内存优化）
 * 2. 加载 UI 资源内容
 * 3. 处理 JavaScript Bridge 通信
 * 4. 提供内嵌和全屏两种渲染模式
 *
 * 内存优化策略：
 * - 限制最多 MAX_ACTIVE_WEBVIEWS 个活跃 WebView
 * - 超过限制时销毁最旧的
 * - 支持内存压力时主动释放
 */
class MCPAppsRenderer(
    private val context: Context,
    private val mcpManager: MCPManager,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "MCPAppsRenderer"
        private const val MAX_ACTIVE_WEBVIEWS = 2  // 最多同时存在 2 个 WebView
    }

    // 活跃的 WebView 列表（按创建顺序）
    private val activeWebViews = mutableListOf<WebViewInfo>()

    // 全屏 WebView（单独管理，不参与池化）
    private var fullscreenWebView: WebView? = null
    private var fullscreenBridge: MCPAppsBridge? = null

    /**
     * WebView 信息封装
     */
    data class WebViewInfo(
        val id: String,
        val webView: WebView,
        val bridge: MCPAppsBridge,
        val serverId: String,
        val uiUri: String,
        var isFullscreen: Boolean = false
    )

    /**
     * 渲染状态
     */
    sealed class RenderState {
        data object Idle : RenderState()
        data class Loading(val uri: String) : RenderState()
        data class Loaded(val uri: String) : RenderState()
        data class Error(val message: String) : RenderState()
    }

    private val _renderState = kotlinx.coroutines.flow.MutableStateFlow<RenderState>(RenderState.Idle)
    val renderState: kotlinx.coroutines.flow.StateFlow<RenderState> = _renderState

    /**
     * 创建内嵌 WebView
     * 用于在消息气泡中显示小型 UI
     *
     * 内存优化：超过 MAX_ACTIVE_WEBVIEWS 时销毁最旧的
     */
    fun createEmbeddedWebView(
        container: FrameLayout,
        serverId: String,
        uiUri: String,
        width: Int = FrameLayout.LayoutParams.MATCH_PARENT,
        height: Int = 400
    ): WebView {
        // 内存优化：超过限制时销毁最旧的 WebView
        while (activeWebViews.size >= MAX_ACTIVE_WEBVIEWS) {
            val oldest = activeWebViews.removeAt(0)
            destroyWebView(oldest)
            Log.d(TAG, "Destroyed oldest WebView to limit memory, remaining: ${activeWebViews.size}")
        }

        val webViewId = UUID.randomUUID().toString()
        val webView = WebView(context).apply {
            layoutParams = FrameLayout.LayoutParams(width, height)
        }

        val bridge = setupWebView(webView, serverId)
        container.addView(webView)

        loadUIResource(webView, serverId, uiUri)

        val info = WebViewInfo(
            id = webViewId,
            webView = webView,
            bridge = bridge,
            serverId = serverId,
            uiUri = uiUri
        )
        activeWebViews.add(info)

        Log.d(TAG, "Created WebView $webViewId, total active: ${activeWebViews.size}")
        return webView
    }

    /**
     * 创建全屏 WebView
     * 用于显示完整的交互式 UI
     */
    fun createFullscreenWebView(
        serverId: String,
        uiUri: String
    ): WebView {
        // 先清理之前的全屏 WebView
        cleanupFullscreen()

        val webView = WebView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        fullscreenBridge = setupWebView(webView, serverId)
        loadUIResource(webView, serverId, uiUri)

        fullscreenWebView = webView

        Log.d(TAG, "Created fullscreen WebView")
        return webView
    }

    /**
     * 配置 WebView
     * @return 创建的 MCPAppsBridge 实例
     */
    private fun setupWebView(webView: WebView, serverId: String): MCPAppsBridge {
        // 应用安全配置
        MCPAppsConfig.configureWebView(webView)

        // 创建 JavaScript Bridge
        val bridge = MCPAppsBridge(
            mcpManager = mcpManager,
            serverId = serverId,
            onResponse = { json ->
                sendToWebView(webView, json)
            },
            onOpenLink = { url ->
                openExternalLink(url)
            },
            onUIMessage = { type, data ->
                handleUIMessage(type, data)
            }
        )

        // 注入 JavaScript Interface
        webView.addJavascriptInterface(bridge, "MCPAppsHost")

        // 设置 WebViewClient
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                Log.d(TAG, "Page finished loading: $url")
                _renderState.value = RenderState.Loaded(url ?: "")
            }

            override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                super.onReceivedError(view, errorCode, description, failingUrl)
                Log.e(TAG, "WebView error: $description")
                _renderState.value = RenderState.Error(description ?: "Unknown error")
            }
        }

        // 设置 WebChromeClient（用于处理 console.log 等）
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: android.webkit.ConsoleMessage?): Boolean {
                Log.d("MCPApps-Console", message?.message() ?: "")
                return true
            }
        }

        return bridge
    }

    /**
     * 加载 UI 资源
     */
    private fun loadUIResource(webView: WebView, serverId: String, uiUri: String) {
        _renderState.value = RenderState.Loading(uiUri)

        scope.launch {
            try {
                val resource = mcpManager.fetchUIResource(serverId, uiUri)

                if (resource == null) {
                    withContext(Dispatchers.Main) {
                        _renderState.value = RenderState.Error("Failed to fetch UI resource")
                        loadErrorPage(webView, "无法加载 UI 资源")
                    }
                    return@launch
                }

                // 检查 MIME 类型
                if (!resource.mimeType.contains("text/html", ignoreCase = true)) {
                    withContext(Dispatchers.Main) {
                        _renderState.value = RenderState.Error("Invalid MIME type: ${resource.mimeType}")
                        loadErrorPage(webView, "不支持的资源类型")
                    }
                    return@launch
                }

                // 获取 HTML 内容
                val htmlContent = when {
                    resource.text != null -> resource.text
                    resource.blob != null -> {
                        // Base64 解码
                        try {
                            android.util.Base64.decode(resource.blob, android.util.Base64.DEFAULT)
                                .toString(Charsets.UTF_8)
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to decode base64 content", e)
                            null
                        }
                    }
                    else -> null
                }

                if (htmlContent.isNullOrBlank()) {
                    withContext(Dispatchers.Main) {
                        _renderState.value = RenderState.Error("Empty content")
                        loadErrorPage(webView, "UI 资源内容为空")
                    }
                    return@launch
                }

                // 包装 HTML 内容
                val wrappedHtml = MCPAppsConfig.wrapHTMLContent(htmlContent)

                withContext(Dispatchers.Main) {
                    webView.loadDataWithBaseURL(
                        "https://mcp-apps.local/",  // 基础 URL
                        wrappedHtml,
                        "text/html",
                        "UTF-8",
                        null
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load UI resource", e)
                withContext(Dispatchers.Main) {
                    _renderState.value = RenderState.Error(e.message ?: "Unknown error")
                    loadErrorPage(webView, "加载失败: ${e.message}")
                }
            }
        }
    }

    /**
     * 发送消息到 WebView
     */
    private fun sendToWebView(webView: WebView, json: String) {
        val escapedJson = json.replace("'", "\\'").replace("\n", "\\n")
        val js = "window.postMessage($escapedJson, '*');"
        webView.evaluateJavascript(js, null)
    }

    /**
     * 加载错误页面
     */
    private fun loadErrorPage(webView: WebView, message: String) {
        val errorHtml = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <style>
                    body {
                        display: flex;
                        justify-content: center;
                        align-items: center;
                        height: 100vh;
                        margin: 0;
                        font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                        background: #f5f5f5;
                        color: #666;
                    }
                    .error {
                        text-align: center;
                        padding: 20px;
                    }
                    .icon { font-size: 48px; margin-bottom: 16px; }
                    .message { font-size: 14px; }
                </style>
            </head>
            <body>
                <div class="error">
                    <div class="icon">⚠️</div>
                    <div class="message">$message</div>
                </div>
            </body>
            </html>
        """.trimIndent()

        webView.loadDataWithBaseURL(null, errorHtml, "text/html", "UTF-8", null)
    }

    /**
     * 打开外部链接
     */
    private fun openExternalLink(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open link: $url", e)
        }
    }

    /**
     * 处理 UI 自定义消息
     */
    private fun handleUIMessage(type: String, data: Map<String, Any?>?) {
        Log.d(TAG, "UI Message: type=$type, data=$data")
        // 子类可以覆盖此方法处理自定义消息
    }

    /**
     * 销毁单个 WebView
     */
    private fun destroyWebView(info: WebViewInfo) {
        info.bridge.notifyResourceTeardown()
        info.webView.apply {
            removeJavascriptInterface("MCPAppsHost")
            loadUrl("about:blank")
            // 从父容器移除
            (parent as? FrameLayout)?.removeView(this)
            destroy()
        }
    }

    /**
     * 清理全屏 WebView
     */
    fun cleanupFullscreen() {
        fullscreenBridge?.notifyResourceTeardown()
        fullscreenWebView?.let { webView ->
            webView.removeJavascriptInterface("MCPAppsHost")
            webView.loadUrl("about:blank")
            (webView.parent as? FrameLayout)?.removeView(webView)
            webView.destroy()
        }
        fullscreenWebView = null
        fullscreenBridge = null
    }

    /**
     * 清理所有资源
     */
    fun cleanup() {
        // 清理所有活跃的 WebView
        activeWebViews.forEach { info ->
            destroyWebView(info)
        }
        activeWebViews.clear()

        // 清理全屏 WebView
        cleanupFullscreen()

        _renderState.value = RenderState.Idle
        Log.d(TAG, "All WebViews cleaned up")
    }

    /**
     * 释放非可见的 WebView（内存压力时调用）
     * @param visibleWebViewIds 当前可见的 WebView ID 列表
     */
    fun releaseInactiveWebViews(visibleWebViewIds: Set<String>) {
        val toRemove = activeWebViews.filter { it.id !in visibleWebViewIds }
        toRemove.forEach { info ->
            destroyWebView(info)
            activeWebViews.remove(info)
        }
        Log.d(TAG, "Released ${toRemove.size} inactive WebViews, remaining: ${activeWebViews.size}")
    }

    /**
     * 获取当前活跃 WebView 数量
     */
    fun getActiveWebViewCount(): Int = activeWebViews.size

    /**
     * 获取当前活跃 WebView ID 列表
     */
    fun getActiveWebViewIds(): Set<String> = activeWebViews.map { it.id }.toSet()

    /**
     * 根据 ID 获取 WebView
     */
    fun getWebViewById(id: String): WebView? {
        return activeWebViews.find { it.id == id }?.webView
    }

    /**
     * 暂停所有 WebView（Activity onPause 时调用）
     */
    fun onPause() {
        activeWebViews.forEach { it.webView.onPause() }
        fullscreenWebView?.onPause()
    }

    /**
     * 恢复所有 WebView（Activity onResume 时调用）
     */
    fun onResume() {
        activeWebViews.forEach { it.webView.onResume() }
        fullscreenWebView?.onResume()
    }
}
```

- [ ] **Step 2: 提交渲染管理器**

```bash
git add app/src/main/java/com/example/chat/core/protocol/mcpapps/MCPAppsRenderer.kt
git commit -m "feat(mcp-apps): add WebView renderer manager"
```

---

## Task 7: 创建 MCP App 消息布局

**Files:**
- Create: `D:\APP\chat\app\src\main\res\layout\item_message_mcp_app.xml`

- [ ] **Step 1: 创建消息布局文件**

```xml
<?xml version="1.0" encoding="utf-8"?>
<androidx.constraintlayout.widget.ConstraintLayout xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    xmlns:tools="http://schemas.android.com/tools"
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    android:padding="8dp">

    <!-- Bot 头像 -->
    <ImageView
        android:id="@+id/imageAvatar"
        android:layout_width="36dp"
        android:layout_height="36dp"
        android:layout_marginStart="8dp"
        android:contentDescription="Bot Avatar"
        android:scaleType="centerCrop"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintTop_toTopOf="parent"
        tools:src="@drawable/ic_bot_avatar" />

    <!-- MCP App 容器 -->
    <androidx.cardview.widget.CardView
        android:id="@+id/cardMCPApp"
        android:layout_width="0dp"
        android:layout_height="wrap_content"
        android:layout_marginStart="8dp"
        android:layout_marginEnd="32dp"
        app:cardBackgroundColor="#FFFFFF"
        app:cardCornerRadius="16dp"
        app:cardElevation="2dp"
        app:layout_constraintEnd_toEndOf="parent"
        app:layout_constraintStart_toEndOf="@id/imageAvatar"
        app:layout_constraintTop_toTopOf="parent">

        <LinearLayout
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:orientation="vertical">

            <!-- 标题栏 -->
            <LinearLayout
                android:id="@+id/headerContainer"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:background="#F5F5F5"
                android:gravity="center_vertical"
                android:orientation="horizontal"
                android:padding="12dp"
                android:visibility="gone"
                tools:visibility="visible">

                <ImageView
                    android:id="@+id/imageAppIcon"
                    android:layout_width="24dp"
                    android:layout_height="24dp"
                    android:src="@drawable/ic_apps"
                    app:tint="@color/primary" />

                <TextView
                    android:id="@+id/textAppName"
                    android:layout_width="0dp"
                    android:layout_height="wrap_content"
                    android:layout_marginStart="8dp"
                    android:layout_weight="1"
                    android:ellipsize="end"
                    android:maxLines="1"
                    android:textColor="@color/text_primary"
                    android:textSize="14sp"
                    android:textStyle="bold"
                    tools:text="Interactive App" />

                <!-- 全屏按钮 -->
                <ImageButton
                    android:id="@+id/btnFullscreen"
                    android:layout_width="32dp"
                    android:layout_height="32dp"
                    android:background="?attr/selectableItemBackgroundBorderless"
                    android:contentDescription="Fullscreen"
                    android:padding="6dp"
                    android:src="@drawable/ic_fullscreen"
                    app:tint="@color/text_secondary" />

            </LinearLayout>

            <!-- WebView 容器 -->
            <FrameLayout
                android:id="@+id/webViewContainer"
                android:layout_width="match_parent"
                android:layout_height="300dp" />

            <!-- 加载状态 -->
            <ProgressBar
                android:id="@+id/progressBar"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_gravity="center"
                android:layout_margin="16dp"
                android:visibility="gone"
                tools:visibility="visible" />

            <!-- 错误状态 -->
            <LinearLayout
                android:id="@+id/errorContainer"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:gravity="center"
                android:orientation="vertical"
                android:padding="16dp"
                android:visibility="gone">

                <TextView
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:text="⚠️"
                    android:textSize="32sp" />

                <TextView
                    android:id="@+id/textError"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:layout_marginTop="8dp"
                    android:textColor="@color/text_secondary"
                    android:textSize="14sp"
                    tools:text="加载失败" />

                <Button
                    android:id="@+id/btnRetry"
                    style="@style/Widget.MaterialComponents.Button.TextButton"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:layout_marginTop="8dp"
                    android:text="重试" />

            </LinearLayout>

        </LinearLayout>

    </androidx.cardview.widget.CardView>

    <!-- 时间戳 -->
    <TextView
        android:id="@+id/textTimestamp"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginStart="52dp"
        android:layout_marginTop="4dp"
        android:textColor="@color/text_hint"
        android:textSize="11sp"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintTop_toBottomOf="@id/cardMCPApp"
        tools:text="12:34" />

</androidx.constraintlayout.widget.ConstraintLayout>
```

- [ ] **Step 2: 创建全屏对话框布局**

创建 `D:\APP\chat\app\src\main\res\layout\dialog_mcp_app_fullscreen.xml`：

```xml
<?xml version="1.0" encoding="utf-8"?>
<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="#FFFFFF">

    <!-- 顶部工具栏 -->
    <androidx.appcompat.widget.Toolbar
        android:id="@+id/toolbar"
        android:layout_width="match_parent"
        android:layout_height="?attr/actionBarSize"
        android:background="#FFFFFF"
        android:elevation="4dp"
        app:navigationIcon="@drawable/ic_close"
        app:title="MCP App"
        app:titleTextColor="@color/text_primary" />

    <!-- WebView 容器 -->
    <FrameLayout
        android:id="@+id/webViewContainer"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:layout_marginTop="?attr/actionBarSize" />

</FrameLayout>
```

- [ ] **Step 3: 提交布局文件**

```bash
git add app/src/main/res/layout/item_message_mcp_app.xml
git add app/src/main/res/layout/dialog_mcp_app_fullscreen.xml
git commit -m "feat(mcp-apps): add MCP App message layouts"
```

---

## Task 8: 扩展 ChatMessageAdapter 支持 MCP App

**Files:**
- Modify: `D:\APP\chat\app\src\main\java\com\example\chat\ui\chat\adapter\ChatMessageAdapter.kt`

- [ ] **Step 1: 添加 VIEW_TYPE_MCP_APP 常量**

在 `ChatMessageAdapter` 的 companion object 中添加：

```kotlin
companion object {
    // ... 现有常量
    private const val VIEW_TYPE_MCP_APP = 8  // MCP App 消息类型
    // ...
}
```

- [ ] **Step 2: 修改 getItemViewType 方法**

在 `getItemViewType` 方法中添加 MCP_APP 类型判断：

```kotlin
override fun getItemViewType(position: Int): Int {
    val message = getItem(position)
    return when {
        message.type == "MCP_APP" -> VIEW_TYPE_MCP_APP
        // ... 其他类型判断
        message.sender == Sender.USER -> VIEW_TYPE_USER
        else -> VIEW_TYPE_BOT
    }
}
```

- [ ] **Step 3: 创建 MCPAppViewHolder**

在 `ChatMessageAdapter` 中添加内部类：

```kotlin
/**
 * MCP App 消息 ViewHolder
 */
inner class MCPAppViewHolder(
    private val binding: ItemMessageMcpAppBinding
) : RecyclerView.ViewHolder(binding.root) {

    private var webView: WebView? = null

    fun bind(message: ChatUiMessage, mcpAppsRenderer: MCPAppsRenderer?) {
        // 设置时间戳
        binding.textTimestamp.text = formatTimestampStatic(message.timestamp)

        // 设置应用名称（如果有）
        val appName = message.content.takeIf { it.isNotBlank() } ?: "Interactive App"
        binding.textAppName.text = appName
        binding.headerContainer.visibility = View.VISIBLE

        // 显示加载状态
        binding.progressBar.visibility = View.VISIBLE
        binding.webViewContainer.visibility = View.GONE
        binding.errorContainer.visibility = View.GONE

        // 获取 UI URI 和 Server ID
        val uiUri = message.mcpAppUri
        val serverId = message.mcpAppServerId

        if (uiUri.isNullOrBlank() || serverId.isNullOrBlank() || mcpAppsRenderer == null) {
            showError("无效的 MCP App 配置")
            return
        }

        // 创建 WebView
        binding.webViewContainer.removeAllViews()
        webView = mcpAppsRenderer.createEmbeddedWebView(
            container = binding.webViewContainer,
            serverId = serverId,
            uiUri = uiUri,
            height = 400
        )

        // 监听渲染状态
        // 注意：需要在 Activity 中设置 lifecycleScope
        binding.progressBar.visibility = View.GONE
        binding.webViewContainer.visibility = View.VISIBLE

        // 全屏按钮
        binding.btnFullscreen.setOnClickListener {
            // 通过回调通知 Activity 打开全屏对话框
            onMCPAppFullscreenClick?.invoke(message)
        }

        // 重试按钮
        binding.btnRetry.setOnClickListener {
            // 重新加载
            mcpAppsRenderer.cleanup()
            webView = mcpAppsRenderer.createEmbeddedWebView(
                container = binding.webViewContainer,
                serverId = serverId,
                uiUri = uiUri,
                height = 400
            )
        }
    }

    private fun showError(message: String) {
        binding.progressBar.visibility = View.GONE
        binding.webViewContainer.visibility = View.GONE
        binding.errorContainer.visibility = View.VISIBLE
        binding.textError.text = message
    }

    fun cleanup() {
        webView?.let {
            it.loadUrl("about:blank")
            binding.webViewContainer.removeView(it)
        }
        webView = null
    }
}
```

- [ ] **Step 4: 修改 onCreateViewHolder 添加 MCP App 支持**

```kotlin
override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
    return when (viewType) {
        VIEW_TYPE_MCP_APP -> {
            val binding = ItemMessageMcpAppBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            MCPAppViewHolder(binding)
        }
        // ... 其他类型
        else -> throw IllegalArgumentException("Unknown view type: $viewType")
    }
}
```

- [ ] **Step 5: 修改 onBindViewHolder 添加 MCP App 支持**

```kotlin
override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
    val message = getItem(position)
    when (holder) {
        is MCPAppViewHolder -> holder.bind(message, mcpAppsRenderer)
        // ... 其他类型
    }
}

override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
    when (holder) {
        is MCPAppViewHolder -> holder.cleanup()
        // ... 其他类型
    }
    super.onViewRecycled(holder)
}
```

- [ ] **Step 6: 添加 MCP Apps 相关属性到 Adapter**

```kotlin
// 添加到 ChatMessageAdapter 类中
private var mcpAppsRenderer: MCPAppsRenderer? = null
private var onMCPAppFullscreenClick: ((ChatUiMessage) -> Unit)? = null

fun setMCPAppsRenderer(renderer: MCPAppsRenderer) {
    mcpAppsRenderer = renderer
}

fun setOnMCPAppFullscreenClick(listener: (ChatUiMessage) -> Unit) {
    onMCPAppFullscreenClick = listener
}
```

- [ ] **Step 7: 提交 Adapter 修改**

```bash
git add app/src/main/java/com/example/chat/ui/chat/adapter/ChatMessageAdapter.kt
git commit -m "feat(mcp-apps): add MCP App message type to ChatMessageAdapter"
```

---

## Task 9: 扩展 ChatUiState 和 ChatUiMessage

**Files:**
- Modify: `D:\APP\chat\app\src\main\java\com\example\chat\ui\chat\ChatUiState.kt`

- [ ] **Step 1: 扩展 ChatUiMessage 添加 MCP App 字段**

在 `ChatUiMessage` 数据类中添加：

```kotlin
data class ChatUiMessage(
    // ... 现有字段
    val mcpAppUri: String? = null,        // MCP App UI 资源 URI (ui://xxx)
    val mcpAppServerId: String? = null,   // MCP Server ID
    val mcpAppToolName: String? = null    // 关联的工具名称
)
```

- [ ] **Step 2: 提交状态修改**

```bash
git add app/src/main/java/com/example/chat/ui/chat/ChatUiState.kt
git commit -m "feat(mcp-apps): add MCP App fields to ChatUiMessage"
```

---

## Task 10: 集成 MCPAppsRenderer 到 ChatActivity

**Files:**
- Modify: `D:\APP\chat\app\src\main\java\com\example\chat\ui\chat\ChatActivity.kt`

- [ ] **Step 1: 添加 MCPAppsRenderer 属性**

在 `ChatActivity` 中添加：

```kotlin
// 在类属性区域添加
private lateinit var mcpAppsRenderer: MCPAppsRenderer
```

- [ ] **Step 2: 在 onCreate 中初始化 MCPAppsRenderer**

在 `onCreate` 方法的 `setupUI()` 调用之前添加：

```kotlin
// 初始化 MCP Apps 渲染器
mcpAppsRenderer = MCPAppsRenderer(
    context = this,
    mcpManager = viewModel.getMCPManager(),
    scope = lifecycleScope
)
adapter.setMCPAppsRenderer(mcpAppsRenderer)
adapter.setOnMCPAppFullscreenClick { message ->
    showMCPAppFullscreenDialog(message)
}
```

- [ ] **Step 3: 添加全屏对话框方法**

在 `ChatActivity` 中添加：

```kotlin
/**
 * 显示 MCP App 全屏对话框
 */
private fun showMCPAppFullscreenDialog(message: ChatUiMessage) {
    val uiUri = message.mcpAppUri
    val serverId = message.mcpAppServerId

    if (uiUri.isNullOrBlank() || serverId.isNullOrBlank()) {
        Snackbar.make(binding.root, "无效的 MCP App 配置", Snackbar.LENGTH_SHORT).show()
        return
    }

    val dialogView = layoutInflater.inflate(R.layout.dialog_mcp_app_fullscreen, null)
    val toolbar = dialogView.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
    val webViewContainer = dialogView.findViewById<FrameLayout>(R.id.webViewContainer)

    toolbar.title = message.content.takeIf { it.isNotBlank() } ?: "MCP App"
    toolbar.setNavigationOnClickListener {
        // 关闭对话框时清理 WebView
        mcpAppsRenderer.cleanupFullscreen()
        dialog.dismiss()
    }

    // 创建全屏 WebView
    val fullscreenWebView = mcpAppsRenderer.createFullscreenWebView(serverId, uiUri)
    webViewContainer.addView(fullscreenWebView)

    val dialog = AlertDialog.Builder(this, R.style.FullScreenDialog)
        .setView(dialogView)
        .create()

    dialog.window?.setLayout(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )

    dialog.show()
}
```

- [ ] **Step 4: 在生命周期方法中管理 MCPAppsRenderer**

在 `onPause` 和 `onResume` 中添加：

```kotlin
override fun onPause() {
    super.onPause()
    // ... 现有代码
    mcpAppsRenderer.onPause()
}

override fun onResume() {
    super.onResume()
    // ... 现有代码
    mcpAppsRenderer.onResume()
}

override fun onDestroy() {
    super.onDestroy()
    mcpAppsRenderer.cleanup()
}

/**
 * 内存压力时主动释放 WebView
 */
override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    when (level) {
        TRIM_MEMORY_RUNNING_LOW -> {
            // 内存紧张：释放非可见的 WebView
            val visibleIds = mcpAppsRenderer.getActiveWebViewIds()
            mcpAppsRenderer.releaseInactiveWebViews(visibleIds)
        }
        TRIM_MEMORY_RUNNING_CRITICAL -> {
            // 内存严重：释放所有 WebView
            mcpAppsRenderer.cleanup()
        }
    }
}
```

- [ ] **Step 5: 在 ChatViewModel 中添加 getMCPManager 方法**

在 `ChatViewModel.kt` 中添加：

```kotlin
/**
 * 获取 MCPManager 实例（供 MCPAppsRenderer 使用）
 */
fun getMCPManager(): MCPManager {
    return mcpController.getMCPManager()
}
```

- [ ] **Step 6: 在 McpController 中添加 getMCPManager 方法**

找到 `McpController.kt` 并添加：

```kotlin
/**
 * 获取 MCPManager 实例
 */
fun getMCPManager(): MCPManager {
    return mcpManager
}
```

- [ ] **Step 7: 提交 ChatActivity 集成**

```bash
git add app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt
git add app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt
git commit -m "feat(mcp-apps): integrate MCPAppsRenderer into ChatActivity"
```

---

## Task 11: 处理 LLM 返回的 MCP App 工具调用

**Files:**
- Modify: `D:\APP\chat\app\src\main\java\com\example\chat\core\chat\ChatOrchestrator.kt` (或相关文件)

- [ ] **Step 1: 识别带有 UI 引用的工具调用**

在处理工具调用的逻辑中，检查工具是否有 `_meta.ui.resourceUri`：

```kotlin
// 在工具调用处理逻辑中添加
fun handleToolCall(toolCall: ToolCall): ChatUiMessage? {
    val tool = mcpManager.getToolByName(toolCall.name)

    // 检查是否是 MCP App 工具
    val uiUri = tool?.meta?.ui?.resourceUri
    if (uiUri != null) {
        val serverId = mcpManager.getServerIdByToolName(toolCall.name)

        // 执行工具调用
        val result = mcpManager.invokeTool(serverId ?: "", toolCall.name, toolCall.arguments)

        // 如果工具执行成功，返回 MCP App 消息
        if (result.success) {
            return ChatUiMessage(
                id = UUID.randomUUID().toString(),
                sender = Sender.BOT,
                type = "MCP_APP",
                content = tool.description,
                timestamp = System.currentTimeMillis(),
                mcpAppUri = uiUri,
                mcpAppServerId = serverId,
                mcpAppToolName = toolCall.name
            )
        }
    }

    return null
}
```

- [ ] **Step 2: 提交工具调用处理**

```bash
git add app/src/main/java/com/example/chat/core/chat/ChatOrchestrator.kt
git commit -m "feat(mcp-apps): handle MCP App tool calls in ChatOrchestrator"
```

---

## Task 12: 添加全屏对话框样式

**Files:**
- Modify: `D:\APP\chat\app\src\main\res\values\themes.xml`

- [ ] **Step 1: 添加全屏对话框样式**

在 `themes.xml` 中添加：

```xml
<!-- 全屏对话框样式 -->
<style name="FullScreenDialog" parent="Theme.MaterialComponents.Light.NoActionBar">
    <item name="android:windowNoTitle">true</item>
    <item name="android:windowFullscreen">false</item>
    <item name="android:windowIsFloating">false</item>
    <item name="android:windowBackground">@android:color/white</item>
    <item name="android:windowEnterAnimation">@anim/fade_in</item>
    <item name="android:windowExitAnimation">@anim/fade_out</item>
</style>
```

- [ ] **Step 2: 提交样式修改**

```bash
git add app/src/main/res/values/themes.xml
git commit -m "feat(mcp-apps): add fullscreen dialog style"
```

---

## Task 13: 添加必要的图标资源

**Files:**
- Create: `D:\APP\chat\app\src\main\res\drawable\ic_apps.xml`
- Create: `D:\APP\chat\app\src\main\res\drawable\ic_fullscreen.xml`

- [ ] **Step 1: 创建 ic_apps.xml**

```xml
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
    <path
        android:fillColor="#000000"
        android:pathData="M4,8h4V4H4v4zM10,20h4v-4h-4v4zM4,20h4v-4H4v4zM4,14h4v-4H4v4zM10,14h4v-4h-4v4zM16,4v4h4V4h-4zM10,8h4V4h-4v4zM16,14h4v-4h-4v4zM16,20h4v-4h-4v4z"/>
</vector>
```

- [ ] **Step 2: 创建 ic_fullscreen.xml**

```xml
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
    <path
        android:fillColor="#000000"
        android:pathData="M7,14H5v5h5v-2H7v-3zM5,10h2V7h3V5H5v5zM17,17h-3v2h5v-5h-2v3zM14,5v2h3v3h2V5h-5z"/>
</vector>
```

- [ ] **Step 3: 提交图标资源**

```bash
git add app/src/main/res/drawable/ic_apps.xml
git add app/src/main/res/drawable/ic_fullscreen.xml
git commit -m "feat(mcp-apps): add app and fullscreen icons"
```

---

## Task 14: 单元测试

**Files:**
- Create: `D:\APP\chat\app\src\test\java\com\example\chat\core\protocol\mcpapps\MCPAppsBridgeTest.kt`
- Create: `D:\APP\chat\app\src\test\java\com\example\chat\core\protocol\mcpapps\MCPAppsConfigTest.kt`

- [ ] **Step 1: 创建 MCPAppsBridgeTest**

```kotlin
package com.example.chat.core.protocol.mcpapps

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class MCPAppsBridgeTest {

    private val gson = Gson()

    @Test
    fun `parse valid JSON-RPC request`() {
        val json = """{"jsonrpc":"2.0","id":"123","method":"tools/call","params":{"name":"test"}}"""
        val request = parseMCPAppsMessage(gson, json)

        assertNotNull(request)
        assertEquals("2.0", request?.jsonrpc)
        assertEquals("123", request?.id)
        assertEquals("tools/call", request?.method)
    }

    @Test
    fun `parse invalid JSON returns null`() {
        val json = "not valid json"
        val request = parseMCPAppsMessage(gson, json)

        assertNull(request)
    }

    @Test
    fun `MCPAppsResponse serialization`() {
        val response = MCPAppsResponse(
            id = "123",
            result = mapOf("success" to true)
        )
        val json = response.toJson(gson)

        assertTrue(json.contains("\"id\":\"123\""))
        assertTrue(json.contains("\"success\":true"))
    }

    @Test
    fun `MCPAppsResponse error serialization`() {
        val response = MCPAppsResponse(
            id = "123",
            error = MCPAppsError(-32000, "Test error")
        )
        val json = response.toJson(gson)

        assertTrue(json.contains("\"code\":-32000"))
        assertTrue(json.contains("\"message\":\"Test error\""))
    }
}
```

- [ ] **Step 2: 创建 MCPAppsConfigTest**

```kotlin
package com.example.chat.core.protocol.mcpapps

import org.junit.Assert.*
import org.junit.Test

class MCPAppsConfigTest {

    @Test
    fun `wrapHTMLContent adds CSP and script to html with head`() {
        val html = "<html><head></head><body>Test</body></html>"
        val wrapped = MCPAppsConfig.wrapHTMLContent(html)

        assertTrue("Should contain CSP", wrapped.contains("Content-Security-Policy"))
        assertTrue("Should contain runtime script", wrapped.contains("window.MCPApps"))
        assertTrue("Should contain original content", wrapped.contains("Test"))
    }

    @Test
    fun `wrapHTMLContent wraps plain HTML fragment`() {
        val html = "<div>Hello World</div>"
        val wrapped = MCPAppsConfig.wrapHTMLContent(html)

        assertTrue("Should contain DOCTYPE", wrapped.contains("<!DOCTYPE html>"))
        assertTrue("Should contain CSP", wrapped.contains("Content-Security-Policy"))
        assertTrue("Should contain runtime script", wrapped.contains("window.MCPApps"))
        assertTrue("Should contain original content", wrapped.contains("Hello World"))
    }

    @Test
    fun `generateRuntimeScript contains required methods`() {
        val script = MCPAppsConfig.generateRuntimeScript()

        assertTrue("Should have callTool method", script.contains("callTool"))
        assertTrue("Should have sendMessage method", script.contains("sendMessage"))
        assertTrue("Should have openLink method", script.contains("openLink"))
        assertTrue("Should have MCPAppsHost reference", script.contains("MCPAppsHost"))
    }
}
```

- [ ] **Step 3: 运行测试验证**

```bash
./gradlew test --tests "com.example.chat.core.protocol.mcpapps.*"
```

- [ ] **Step 4: 提交测试文件**

```bash
git add app/src/test/java/com/example/chat/core/protocol/mcpapps/
git commit -m "test(mcp-apps): add unit tests for MCP Apps components"
```

---

## Task 15: 集成测试与文档

**Files:**
- Create: `D:\APP\chat\docs\MCP_APPS_INTEGRATION.md`

- [ ] **Step 1: 创建集成文档**

```markdown
# MCP Apps 集成文档

## 概述

MCP Apps 是 MCP 协议的扩展，允许在聊天界面中渲染交互式 UI。本文档描述如何在 Android 应用中使用 MCP Apps 功能。

## 架构

```
┌─────────────────────────────────────────────────────────────┐
│                      Android App                             │
├─────────────────────────────────────────────────────────────┤
│  ChatActivity                                                │
│       │                                                      │
│       ├── MCPAppsRenderer                                    │
│       │       ├── WebView (Sandbox)                         │
│       │       │       └── HTML5 UI Bundle                   │
│       │       └── MCPAppsBridge (JS Interface)              │
│       │                                                      │
│       └── MCPManager                                         │
│               ├── invokeTool()                              │
│               └── fetchUIResource()                         │
└─────────────────────────────────────────────────────────────┘
```

## 使用方式

### 1. MCP Server 配置

MCP Server 需要在工具定义中添加 `_meta.ui.resourceUri` 字段：

```json
{
  "name": "show_weather",
  "description": "显示天气信息",
  "inputSchema": { ... },
  "_meta": {
    "ui": {
      "resourceUri": "ui://weather-server/weather-widget"
    }
  }
}
```

### 2. UI 资源格式

UI 资源通过 `resources/read` 方法返回：

```json
{
  "contents": [{
    "uri": "ui://weather-server/weather-widget",
    "mimeType": "text/html;profile=mcp-app",
    "text": "<html>...</html>"
  }]
}
```

### 3. JavaScript API

UI Bundle 内可以使用以下 JavaScript API：

```javascript
// 调用 MCP 工具
MCPApps.callTool('get_weather', { city: 'Beijing' })
  .then(result => console.log(result))
  .catch(error => console.error(error));

// 发送自定义消息
MCPApps.sendMessage('user_action', { action: 'click', target: 'button1' });

// 打开外部链接
MCPApps.openLink('https://example.com');

// 原始 postMessage 方式
window.mcpPostMessage({
  jsonrpc: '2.0',
  id: 'req-123',
  method: 'tools/call',
  params: { name: 'tool_name', arguments: {} }
});

// 监听响应
window.addEventListener('message', (event) => {
  if (event.data.id === 'req-123') {
    console.log('Result:', event.data.result);
  }
});
```

## 安全考虑

1. **WebView 沙箱**: UI 在隔离的 WebView 中运行
2. **CSP 策略**: 限制资源加载来源
3. **文件访问禁用**: 禁止访问本地文件系统
4. **URL 验证**: 只允许打开 http/https 链接

## 调试

启用 WebView 调试：

```kotlin
WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
```

在 Chrome 中访问 `chrome://inspect` 查看 WebView 内容。
```

- [ ] **Step 2: 提交文档**

```bash
git add docs/MCP_APPS_INTEGRATION.md
git commit -m "docs(mcp-apps): add integration documentation"
```

---

## Task 16: 最终集成与验证

- [ ] **Step 1: 编译项目验证无错误**

```bash
./gradlew assembleDebug
```

- [ ] **Step 2: 运行应用验证基本功能**

```bash
./gradlew installDebug
```

- [ ] **Step 3: 创建最终提交**

```bash
git add -A
git commit -m "feat(mcp-apps): complete MCP Apps integration

- Add ToolMeta and UIReference data models
- Extend MCPManager with fetchUIResource method
- Create MCPAppsRenderer for WebView management
- Create MCPAppsBridge for JavaScript-Kotlin communication
- Add MCP App message type to ChatMessageAdapter
- Integrate MCPAppsRenderer into ChatActivity
- Add unit tests and documentation"
```

---

## 验证清单

- [ ] MCPTool 数据类包含 `meta` 字段
- [ ] MCPManager.fetchUIResource() 方法正常工作
- [ ] MCPAppsBridge 正确处理 JSON-RPC 消息
- [ ] WebView 正确渲染 HTML 内容
- [ ] JavaScript 可以调用 Kotlin 方法
- [ ] Kotlin 可以发送消息到 JavaScript
- [ ] 全屏对话框正常显示
- [ ] 单元测试全部通过
- [ ] 无编译错误
- [ ] 无运行时崩溃
- [ ] 内存优化生效：最多 2 个 WebView 同时存在
- [ ] onTrimMemory 正确释放 WebView

---

## 风险与注意事项

1. **WebView 内存泄漏**: 确保在 Activity/Fragment 销毁时调用 `mcpAppsRenderer.cleanup()`
2. **线程安全**: JavaScript Interface 方法在主线程调用，耗时操作需要切换到 IO 线程
3. **安全风险**: UI 内容来自 MCP Server，需要验证来源可信
4. **兼容性**: 不同 Android 版本的 WebView 行为可能有差异，需要测试
5. **内存压力**: 单个 WebView 约 50-80 MB，已实现限制策略，但仍需监控

## 内存优化策略总结

| 策略 | 实现位置 | 说明 |
|------|----------|------|
| 限制数量 | MCPAppsRenderer | 最多同时 2 个活跃 WebView |
| 主动销毁 | createEmbeddedWebView | 超过限制时销毁最旧的 |
| 内存压力响应 | ChatActivity.onTrimMemory | 系统内存紧张时主动释放 |
| 全屏分离 | cleanupFullscreen | 全屏 WebView 单独管理，关闭即销毁 |
| 生命周期管理 | onPause/onResume | 正确暂停/恢复 WebView |

## 后续优化建议

1. **缓存机制**: 缓存已加载的 UI 资源，减少网络请求
2. **预加载**: 在工具列表获取时预加载 UI 资源
3. **离线支持**: 支持离线模式下的 UI 渲染
4. **动画优化**: 添加加载动画和过渡效果
5. **性能监控**: 添加 WebView 性能监控和日志
6. **WebView 池化**: 复用 WebView 实例，减少创建开销（可选进阶优化）
