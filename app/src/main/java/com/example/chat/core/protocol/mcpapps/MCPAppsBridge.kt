package com.example.chat.core.protocol.mcpapps

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.chat.core.protocol.InvokeResult
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.mcpapps.metrics.RenderMetricsCollector
import com.example.chat.infra.utils.SecureLog
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * MCP Apps JavaScript Interface 桥接类
 *
 * 处理 WebView 与 Kotlin 之间的通信：
 * - 接收 WebView 的 JSON-RPC 请求
 * - 调用 MCP Manager 执行工具
 * - 发送响应回 WebView
 *
 * P2 优化：
 * - 调用频率限制：防止 WebView 频繁调用导致主线程卡顿
 * - 消息批处理：合并多个通知消息，减少 IPC 开销
 * - invokeToken 去重：同一工具+同一参数的重复请求自动共享结果，防止双击重复调用
 */
class MCPAppsBridge(
    private val mcpManager: MCPManager,
    private val serverId: String,
    private val scope: CoroutineScope,
    /**
     * Phase 1 A-2：本 Bridge 实例对应的 capability，由 Renderer 在 setupWebView 时颁发并传入。
     * 暴露为公开 val，便于 Renderer 在 destroyWebView 时调用 [AppCapabilityIssuer.revoke] 主动失效。
     */
    val appCapability: AppCapability,
    private val capabilityIssuer: AppCapabilityIssuer,
    private val onResponse: (String) -> Unit,
    private val onOpenLink: (String) -> Unit,
    private val onUIMessage: (String, Map<String, Any?>?) -> Unit,
    private val onSizeChanged: ((Int, Int) -> Unit)? = null,
    private val onInitialized: (() -> Unit)? = null,
    private val onJsRafReady: ((String) -> Unit)? = null  // Layer2: JS Runtime 首帧就绪
) {
    companion object {
        private const val TAG = "MCPAppsBridge"
        private const val RATE_LIMIT_MAX_CALLS = 50
        private const val RATE_LIMIT_WINDOW_MS = 5000L
        private const val BATCH_FLUSH_INTERVAL_MS = 50L
    }

    private val gson = Gson()
    private val mainHandler = Handler(Looper.getMainLooper())

    // P2: 调用频率限制器
    private val rateLimiter = RateLimiter(RATE_LIMIT_MAX_CALLS, RATE_LIMIT_WINDOW_MS)

    // invokeToken 去重：正在执行的工具调用（invokeToken → Deferred）
    // 只去重"正在执行中"的重复请求（如双击），不缓存已完成结果（避免写操作后读操作返回旧数据）
    private val pendingInvocations = ConcurrentHashMap<String, CompletableDeferred<InvokeResult>>()

    // P2: 消息批处理
    private val batchedMessages = mutableListOf<String>()
    private val batchLock = Any()
    private var batchFlushRunnable: Runnable? = null

    /**
     * P2: 频率限制器
     * 使用滑动窗口算法，限制每个接口的调用频率
     */
    private class RateLimiter(
        private val maxCalls: Int,
        private val windowMs: Long
    ) {
        private val timestamps = LinkedHashMap<Long, Long>() // timestamp -> count
        private val lock = Any()

        fun tryAcquire(): Boolean {
            synchronized(lock) {
                val now = System.currentTimeMillis()
                // 清理过期的时间戳
                val iterator = timestamps.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (now - entry.key > windowMs) {
                        iterator.remove()
                    } else {
                        break
                    }
                }
                // 检查是否超过限制
                val totalCalls = timestamps.values.sum()
                if (totalCalls >= maxCalls) {
                    Log.w(TAG, "Rate limit exceeded: $totalCalls calls in ${windowMs}ms window")
                    return false
                }
                // 记录本次调用
                timestamps[now] = (timestamps[now] ?: 0) + 1
                return true
            }
        }
    }

    /**
     * P2: 将消息添加到批处理队列
     */
    private fun addToBatch(message: String) {
        synchronized(batchLock) {
            batchedMessages.add(message)
            // 如果没有待执行的刷新任务，创建一个
            if (batchFlushRunnable == null) {
                batchFlushRunnable = Runnable {
                    flushPendingBatches()
                }
                mainHandler.postDelayed(batchFlushRunnable!!, BATCH_FLUSH_INTERVAL_MS)
            }
        }
    }

    /**
     * P2: 刷新所有待发送的批处理消息
     */
    fun flushPendingBatches() {
        val messages: List<String>
        synchronized(batchLock) {
            if (batchedMessages.isEmpty()) {
                batchFlushRunnable = null
                return
            }
            messages = batchedMessages.toList()
            batchedMessages.clear()
            batchFlushRunnable = null
        }
        // 合并消息并发送
        val combined = messages.joinToString("\n")
        Log.d(TAG, "Flushing ${messages.size} batched messages")
        onResponse(combined)
    }

    /**
     * P2: 设置是否启用频率限制
     */
    fun setRateLimitEnabled(enabled: Boolean) {
        // 目前始终启用，可通过此方法扩展为可配置
        Log.d(TAG, "Rate limit enabled: $enabled")
    }

    /**
     * A-02: 安全化错误信息，移除敏感内容
     * 生产环境仅返回通用错误描述，详细信息只写入 Log
     */
    private fun sanitizeErrorMessage(error: String?): String {
        if (error == null) return "Unknown error"

        // 记录完整错误到日志
        Log.e(TAG, "Full error message (internal): $error")

        // 移除敏感信息模式
        val sanitized = error
            // 移除 URL（可能包含 token、密钥等）
            .replace(Regex("https?://[\\w\\-.]+(:\\d+)?(/[\\w\\-.]*)?"), "[URL]")
            // 移除 token 前缀
            .replace(Regex("(Bearer|token|key|secret|password)[\\s:=]+[\\w\\-]+", RegexOption.IGNORE_CASE), "[TOKEN]")
            // 移除 IP 地址
            .replace(Regex("\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}"), "[IP]")
            // 移除 JSON 中的敏感字段
            .replace(Regex("\"(token|key|secret|password|auth)\"\\s*:\\s*\"[^\"]+\"", RegexOption.IGNORE_CASE), "\"[SENSITIVE]\":\"[REDACTED]\"")
            // 移除路径信息
            .replace(Regex("/[\\w/\\-.]+\\.\\w+"), "[PATH]")

        // 如果错误信息过长或过于技术化，返回通用描述
        return if (sanitized.length > 100 || sanitized.contains("Exception") || sanitized.contains("Error:")) {
            "Operation failed"
        } else {
            sanitized
        }
    }

    /**
     * JavaScript 调用的入口方法
     * 从 WebView 接收 JSON-RPC 消息
     *
     * Phase 1 A-2：在解析前先做两层 capability 校验（防御纵深）：
     * 1. capability 是否仍有效（未被 revoke / 未过期）
     * 2. method 是否在 capability.allowedMethods 白名单中
     * 校验失败立即返回错误码，不进入 handleRequest / handler 链路。
     */
    @android.webkit.JavascriptInterface
    fun postMessage(json: String) {
        SecureLog.d(TAG, "Received from WebView: $json")

        // P2: 频率限制检查（最先，防御高频攻击）
        if (!rateLimiter.tryAcquire()) {
            Log.w(TAG, "Rate limit exceeded, rejecting message")
            sendError(null, -32429, "Rate limit exceeded. Please slow down.")
            return
        }

        // A-2: Capability 有效性校验（防御纵深：WebView 销毁后仍残留的消息）
        if (!capabilityIssuer.isValid(appCapability.token)) {
            SecureLog.w(TAG, "postMessage rejected: capability expired or revoked")
            sendError(null, MCPAppsErrorCode.CAPABILITY_EXPIRED, "Capability expired")
            return
        }

        try {
            val request = gson.fromJson(json, MCPAppsRequest::class.java)
            SecureLog.d(TAG, "Parsed request: method=${request.method}, id=${request.id}, params=${request.params}")

            // 阶段 7.1: 消息分桶埋点（在 capability/method 校验后，确保只统计合法消息）
            recordBridgeMessage(request.method)

            // A-2: Method 白名单校验（在路由前，避免进入不可达分支）
            if (request.method !in appCapability.allowedMethods) {
                SecureLog.w(TAG, "postMessage rejected: method not allowed (method=${request.method})")
                sendError(request.id, MCPAppsErrorCode.METHOD_NOT_ALLOWED, "Method not allowed by capability")
                return
            }

            handleRequest(request)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse request", e)
            sendError(null, -32700, "Parse error: ${e.message}")
        }
    }

    private fun recordBridgeMessage(method: String) {
        val c = metricsCollector ?: return
        val id = metricsWebViewId ?: return
        val s = metricsServerId ?: return
        c.recordBridgeMessage(id, s, method)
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
        Log.d(TAG, "Handling request: method=${request.method}")
        when (request.method) {
            // SDK 标准方法
            MCPAppsProtocol.METHOD_UI_INITIALIZE -> handleUIInitialize(request)
            MCPAppsProtocol.METHOD_TOOLS_CALL -> handleToolsCall(request)
            MCPAppsProtocol.METHOD_UI_MESSAGE -> handleUIMessage(request)
            MCPAppsProtocol.METHOD_UI_OPEN_LINK -> handleOpenLink(request)
            MCPAppsProtocol.METHOD_UI_REQUEST_DISPLAY_MODE -> handleRequestDisplayMode(request)
            MCPAppsProtocol.METHOD_UI_DOWNLOAD_FILE -> handleDownloadFile(request)
            MCPAppsProtocol.METHOD_UI_UPDATE_MODEL_CONTEXT -> handleUpdateModelContext(request)
            MCPAppsProtocol.METHOD_NOTIFICATIONS_MESSAGE -> handleNotification(request)

            // SDK 通知方法（无需响应）
            MCPAppsProtocol.METHOD_UI_NOTIFICATIONS_INITIALIZED -> handleUINotificationsInitialized(request)
            MCPAppsProtocol.METHOD_UI_NOTIFICATIONS_SIZE_CHANGED -> handleUINotificationsSizeChanged(request)
            MCPAppsProtocol.METHOD_UI_NOTIFICATIONS_SANDBOX_READY -> handleUINotificationsSandboxReady(request)
            MCPAppsProtocol.METHOD_UI_NOTIFICATIONS_TOOL_RESULT -> handleUINotificationsToolResult(request)

            // 阶段 6 Layer 5: capability 刷新
            MCPAppsProtocol.METHOD_UI_REFRESH_CAPABILITY -> handleRefreshCapability(request)

            // 兼容旧方法名
            MCPAppsProtocol.METHOD_APP_READY -> handleAppReady(request)

            else -> sendError(request.id, -32601, "Method not found: ${request.method}")
        }
    }

    /**
     * 处理 ui/initialize 请求
     * SDK 初始化 UI，返回 Host 能力
     *
     * B-01: 将响应和通知合并到同一个 mainHandler.post 块中，确保顺序
     */
    private fun handleUIInitialize(request: MCPAppsRequest) {
        Log.d(TAG, "UI initialize request received")
        val response = MCPAppsResponse(
            id = request.id,
            result = mapOf(
                "protocolVersion" to "2026-01-26",
                "hostInfo" to mapOf(
                    "name" to "ai-chat-android",
                    "version" to "1.0.0"
                ),
                "hostCapabilities" to mapOf(
                    "tools" to mapOf("listChanged" to true),
                    "resources" to mapOf("subscribe" to false, "listChanged" to true),
                    "prompts" to mapOf("listChanged" to false)
                ),
                "hostContext" to mapOf(
                    "safeAreaInsets" to mapOf(
                        "top" to 0,
                        "right" to 0,
                        "bottom" to 0,
                        "left" to 0
                    ),
                    "colorScheme" to "dark",
                    "displayMode" to "inline"
                )
            )
        )

        // B-01: 合并响应和通知到同一个 mainHandler.post 块，确保发送顺序
        mainHandler.post {
            // 先发送响应
            onResponse(response.toJson(gson))

            // 再发送初始化完成通知
            val notification = mapOf(
                "jsonrpc" to "2.0",
                "method" to MCPAppsProtocol.METHOD_UI_INITIALIZED,
                "params" to mapOf("initialized" to true)
            )
            onResponse(gson.toJson(notification))
        }
    }

    /**
     * 处理 ui/request-display-mode 请求
     * 请求特定的显示模式
     */
    private fun handleRequestDisplayMode(request: MCPAppsRequest) {
        val params = request.params ?: run {
            sendError(request.id, -32602, "Invalid params: missing params")
            return
        }

        val mode = params["mode"] as? String ?: "app"
        Log.d(TAG, "Request display mode: $mode")

        // 返回实际设置的显示模式
        val response = MCPAppsResponse(
            id = request.id,
            result = mapOf("mode" to mode)
        )
        sendResponse(response)
    }

    /**
     * 处理 ui/download-file 请求
     * 下载文件（暂不支持）
     */
    private fun handleDownloadFile(request: MCPAppsRequest) {
        Log.d(TAG, "Download file request received - not supported")
        val response = MCPAppsResponse(
            id = request.id,
            result = mapOf("success" to false, "error" to "Download not supported")
        )
        sendResponse(response)
    }

    /**
     * 处理 ui/update-model-context 请求
     * 更新模型上下文（暂不处理）
     */
    private fun handleUpdateModelContext(request: MCPAppsRequest) {
        Log.d(TAG, "Update model context request received")
        val response = MCPAppsResponse(
            id = request.id,
            result = mapOf("updated" to true)
        )
        sendResponse(response)
    }

    /**
     * 处理 ui/notifications/initialized 通知
     * SDK 发送的初始化完成通知，无需响应
     */
    private fun handleUINotificationsInitialized(request: MCPAppsRequest) {
        Log.d(TAG, "UI notifications/initialized received: ${request.params}")
        // 这是一个通知，不需要发送响应
        // 通知 Host WebView 初始化完成，可以发送缓存的工具结果
        // 切到主线程再调用，避免竞态条件
        mainHandler.post {
            onInitialized?.invoke()
        }
    }

    /**
     * 处理 ui/notifications/size-changed 通知
     * UI 尺寸变化通知，调整 WebView 高度
     */
    private fun handleUINotificationsSizeChanged(request: MCPAppsRequest) {
        Log.d(TAG, "UI notifications/size-changed received: ${request.params}")

        // 解析尺寸参数
        val params = request.params ?: return
        val width = (params["width"] as? Number)?.toInt() ?: return
        val height = (params["height"] as? Number)?.toInt() ?: return

        // 跳过无效的高度值（可能由 CSS transform 导致）
        if (height <= 0) {
            Log.d(TAG, "Size changed: skipped invalid height=0 (likely from CSS transform)")
            return
        }

        Log.d(TAG, "Size changed: width=$width, height=$height")

        // 在主线程回调调整高度
        mainHandler.post {
            onSizeChanged?.invoke(width, height)
        }
    }

    /**
     * 处理 ui/notifications/sandbox-resource-ready 通知
     * Layer2：JS Runtime 首帧绘制完成通知
     * SDK 发送的沙箱资源就绪通知，无需响应
     */
    private fun handleUINotificationsSandboxReady(request: MCPAppsRequest) {
        val params = request.params
        val source = params?.get("source") as? String ?: "unknown"
        val height = (params?.get("documentHeight") as? Number)?.toInt() ?: 0
        val width = (params?.get("documentWidth") as? Number)?.toInt() ?: 0

        Log.d(TAG, "UI notifications/sandbox-resource-ready received: source=$source, size=${width}x${height}")

        // 通知 Layer2 就绪（JS Runtime 首帧已绘制）
        mainHandler.post {
            onJsRafReady?.invoke(source)
        }
    }

    /**
     * 处理 ui/notifications/tool-result 通知
     * App 处理完 Host 发送的 tool-result 后的确认通知，无需响应
     */
    private fun handleUINotificationsToolResult(request: MCPAppsRequest) {
        Log.d(TAG, "UI notifications/tool-result received: ${request.params}")
        // 这是一个通知，App 确认已处理 tool-result，不需要发送响应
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
     * 阶段 6 Layer 5：处理 capability 刷新请求
     * 前端在检测到 capability 即将过期时主动调用（如 1min 前）。
     * Host 颁发新 token，旧 token 立即失效。
     */
    private fun handleRefreshCapability(request: MCPAppsRequest) {
        SecureLog.d(TAG, "Capability refresh requested")
        val newCap = capabilityIssuer.refresh(appCapability.token)
        if (newCap == null) {
            SecureLog.w(TAG, "Capability refresh failed: old token expired or revoked")
            sendError(request.id, MCPAppsErrorCode.CAPABILITY_EXPIRED, "Capability expired, reinitialize required")
            return
        }
        // 注意：appCapability 是 val（不可变引用），这里更新的是 issuer 内部映射。
        // Bridge 持有的旧 appCapability 在后续调用中仍通过 capabilityIssuer 委托校验，
        // issuer.refresh 已删除旧 token，所以旧 appCapability 的 isValid() 返回 false。
        // 前端响应中返回新 token，前端需要替换本地缓存的 token。
        val response = MCPAppsResponse(
            id = request.id,
            result = mapOf(
                "token" to newCap.token,
                "expiresAtMs" to newCap.expiresAtMs,
            )
        )
        sendResponse(response)
    }

    /**
     * 处理 tools/call 请求
     * B-03: 正确处理 CancellationException
     *
     * invokeToken 去重（仅 pending 阶段）：
     * - 同一 invokeToken 正在执行中 → 新请求等待，共享执行结果（防止双击重复调用）
     * - 不缓存已完成结果 → 避免写操作后读操作返回旧数据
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

        // A-2: Tool 白名单校验（allowedTools 为 null 时不限制，向后兼容现有 HTML）
        if (!capabilityIssuer.isToolAllowed(appCapability.token, toolName)) {
            SecureLog.w(TAG, "tools/call rejected: tool not allowed by capability (tool=$toolName)")
            sendError(request.id, MCPAppsErrorCode.TOOL_NOT_ALLOWED, "Tool not allowed by capability")
            return
        }

        @Suppress("UNCHECKED_CAST")
        val arguments = (params["arguments"] as? Map<String, Any?>) ?: emptyMap()

        // 阶段 6: 参数签名校验（allowedToolArgs 为空时不限制）
        val violations = capabilityIssuer.validateToolArgs(appCapability.token, toolName, arguments)
        if (violations.isNotEmpty()) {
            SecureLog.w(TAG, "tools/call rejected: param violation for $toolName: $violations")
            sendError(request.id, MCPAppsErrorCode.TOOL_NOT_ALLOWED, "参数校验失败: ${violations.values.joinToString("; ")}")
            return
        }

        // invokeToken：由前端 runtime.js 基于 toolName + args 指纹生成
        val invokeToken = params["invokeToken"] as? String ?: ""

        // ─── invokeToken 去重：仅检查正在执行的请求 ───
        if (invokeToken.isNotBlank()) {
            pendingInvocations[invokeToken]?.let { deferred ->
                Log.d(TAG, "invokeToken dedup: sharing pending invocation for $invokeToken")
                scope.launch {
                    try {
                        val result = deferred.await()
                        val response = buildToolResponse(request.id, result)
                        withContext(Dispatchers.Main) { sendResponse(response) }
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main) {
                            sendError(request.id, -32603, "Internal error: ${sanitizeErrorMessage(e.message)}")
                        }
                    }
                }
                return
            }
        }

        // ─── 正常执行 ───
        val deferred = CompletableDeferred<InvokeResult>()
        if (invokeToken.isNotBlank()) {
            pendingInvocations[invokeToken] = deferred
        }

        scope.launch {
            // 阶段 7.1: 端到端 tools/call 耗时埋点
            val toolCallStart = System.currentTimeMillis()
            try {
                val invokeResult = mcpManager.invokeTool(serverId, toolName, arguments)
                deferred.complete(invokeResult)

                val response = buildToolResponse(request.id, invokeResult)

                // 执行完毕，移除 pending（不缓存结果，避免写后读返回旧数据）
                if (invokeToken.isNotBlank()) {
                    pendingInvocations.remove(invokeToken)
                }

                recordToolCall(toolCallStart)
                withContext(Dispatchers.Main) { sendResponse(response) }
            } catch (e: CancellationException) {
                // B-03: 重新抛出 CancellationException，不处理取消
                pendingInvocations.remove(invokeToken)
                recordToolCall(toolCallStart)
                throw e
            } catch (e: Exception) {
                deferred.completeExceptionally(e)
                pendingInvocations.remove(invokeToken)
                recordToolCall(toolCallStart)
                withContext(Dispatchers.Main) {
                    // A-02: 使用安全化的错误信息
                    val safeError = sanitizeErrorMessage(e.message)
                    sendError(request.id, -32603, "Internal error: $safeError")
                }
            }
        }
    }

    /**
     * 阶段 7.1: 记录一次 tools/call 耗时到当前 bridge 关联的 metrics。
     * Bridge 不直接持有 webViewId，由 Renderer 在创建 bridge 时通过 [bindMetrics] 注入。
     */
    private var metricsCollector: RenderMetricsCollector? = null
    private var metricsWebViewId: String? = null
    private var metricsServerId: String? = null

    fun bindMetrics(collector: RenderMetricsCollector, webViewId: String, serverId: String) {
        this.metricsCollector = collector
        this.metricsWebViewId = webViewId
        this.metricsServerId = serverId
    }

    private fun recordToolCall(startMs: Long) {
        val c = metricsCollector ?: return
        val id = metricsWebViewId ?: return
        val s = metricsServerId ?: return
        c.recordToolCall(id, s, System.currentTimeMillis() - startMs)
    }

    /**
     * 构建工具调用响应（成功/失败）
     */
    private fun buildToolResponse(requestId: String?, invokeResult: InvokeResult): MCPAppsResponse {
        return if (invokeResult.success) {
            // 直接返回 MCP 原始结果（包含 content 数组）
            MCPAppsResponse(
                id = requestId,
                result = invokeResult.result
            )
        } else {
            // 返回错误格式
            MCPAppsResponse(
                id = requestId,
                result = mapOf(
                    "content" to listOf(
                        mapOf("type" to "text", "text" to gson.toJson(mapOf("error" to (invokeResult.error ?: "Unknown error"))))
                    ),
                    "isError" to true
                )
            )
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
     * B-04: 若 request.id != null，发送确认响应
     */
    private fun handleNotification(request: MCPAppsRequest) {
        val params = request.params ?: return

        @Suppress("UNCHECKED_CAST")
        val message = params["message"] as? String ?: "Unknown notification"

        Log.d(TAG, "Notification: $message")

        // B-04: 如果请求有 id，发送确认响应
        request.id?.let {
            sendResponse(MCPAppsResponse(id = it, result = mapOf("received" to true)))
        }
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
     * SDK 期望格式: { method: "ui/notifications/tool-input", params: { arguments: {...}  }
     */
    fun notifyToolInput(arguments: Map<String, Any?>) {
        val notification = mapOf(
            "jsonrpc" to "2.0",
            "method" to MCPAppsProtocol.METHOD_UI_TOOL_INPUT,
            "params" to mapOf(
                "arguments" to arguments
            )
        )
        Log.d(TAG, "Sending tool-input notification: arguments=${arguments.keys}")
        onResponse(gson.toJson(notification))
    }

    /**
     * 发送工具结果通知到 WebView
     * SDK 期望格式: { method: "ui/notifications/tool-result", params: CallToolResult }
     * CallToolResult = { content: [...], isError?: boolean }
     */
    fun notifyToolResult(callToolResult: Map<String, Any?>) {
        val notification = mapOf(
            "jsonrpc" to "2.0",
            "method" to MCPAppsProtocol.METHOD_UI_TOOL_RESULT,
            "params" to callToolResult
        )
        Log.d(TAG, "Sending tool-result notification: isError=${callToolResult["isError"]}")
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

    /**
     * 发送 instance 上下文到 WebView（Host → Guest）
     *
     * 在 WebView 加载完成后由 host 调用，携带 instance 关联的 sessionId / taskId
     * 等上下文。HTML 端监听此通知后即可用 sessionId 调 pollClaudeStream。
     *
     * @param sessionId Claude Code sessionId（可选；非 ClaudeCodeTool 调用的卡片为 null）
     * @param taskId 当前活跃的 taskId（可选）
     */
    fun notifyInstanceContext(
        sessionId: String? = null,
        taskId: String? = null,
        extra: Map<String, Any?> = emptyMap(),
    ) {
        val params = buildMap<String, Any?> {
            put("serverId", serverId)
            if (sessionId != null) put("sessionId", sessionId)
            if (taskId != null) put("taskId", taskId)
            putAll(extra)
        }
        val notification = mapOf(
            "jsonrpc" to "2.0",
            "method" to MCPAppsProtocol.METHOD_UI_INSTANCE_CONTEXT,
            "params" to params,
        )
        Log.d(TAG, "Sending instance-context notification: $params")
        onResponse(gson.toJson(notification))
    }
}
