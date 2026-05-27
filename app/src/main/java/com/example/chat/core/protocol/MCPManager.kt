package com.example.chat.core.protocol

import android.util.Log
import com.example.chat.core.protocol.mcpapps.MCPAppsUICache
import com.google.gson.Gson
import com.google.gson.JsonObject
import io.ktor.client.statement.*
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MCP Manager - manages multiple MCP server connections and tools
 */

@Singleton
class MCPManager @Inject constructor(
    private val gson: Gson
) {
    private val _servers = MutableStateFlow<List<MCPServerConfig>>(emptyList())
    val servers: StateFlow<List<MCPServerConfig>> = _servers.asStateFlow()

    private val _availableTools = MutableStateFlow<List<MCPToolWithEnabled>>(emptyList())
    val availableTools: StateFlow<List<MCPToolWithEnabled>> = _availableTools.asStateFlow()

    private val _enabledTools = MutableStateFlow<Set<String>>(emptySet())
    val enabledTools: StateFlow<Set<String>> = _enabledTools.asStateFlow()

    private val _connectionStates = MutableStateFlow<Map<String, ConnectionState>>(emptyMap())
    val connectionStates: StateFlow<Map<String, ConnectionState>> = _connectionStates.asStateFlow()

    private val transports = ConcurrentHashMap<String, MCPTransport>()
    private val serverMessageFlows = ConcurrentHashMap<String, SharedFlow<String>>()

    // 服务器能力缓存
    private val serverCapabilities = ConcurrentHashMap<String, ServerCapabilities>()

    // 本地工具调用处理器 (用于本地MCP服务器如Android工具)
    private val localToolHandlers = ConcurrentHashMap<String, suspend (toolName: String, arguments: Map<String, Any?>) -> InvokeResult>()

    // 游戏级 sessionId 缓存（从工具结果 structuredContent._sessionId 中提取）
    // 用于自动注入到同一服务器的后续工具调用
    private val gameSessions = ConcurrentHashMap<String, String>()

    // UI 缓存管理器
    val uiCache = MCPAppsUICache()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    companion object {
        private const val TAG = "MCPManager"
        private const val RECONNECT_DELAY_MS = 5_000L      // 5s reconnect delay
        private const val MAX_RECONNECT_ATTEMPTS = 3
    }

    fun loadServers(serverConfigs: List<MCPServerConfig>) {
        _servers.value = serverConfigs
        updateAvailableTools()
    }

    /**
     * 注册本地工具调用处理器（用于本地MCP服务器如Android工具）
     * @param serverId 服务器ID
     * @param handler 工具调用处理器
     */
    fun registerLocalToolHandler(
        serverId: String,
        handler: suspend (toolName: String, arguments: Map<String, Any?>) -> InvokeResult
    ) {
        localToolHandlers[serverId] = handler
        // 自动设置该服务器为已连接状态
        _connectionStates.value += (serverId to ConnectionState.Connected)
    }

    /**
     * 注销本地工具处理器
     */
    fun unregisterLocalToolHandler(serverId: String) {
        localToolHandlers.remove(serverId)
        _connectionStates.value -= serverId
    }

    fun addServer(config: MCPServerConfig) {
        _servers.value = _servers.value + config
        updateAvailableTools()
    }

    fun removeServer(serverId: String) {
        disconnectServer(serverId)
        _servers.value = _servers.value.filter { it.id != serverId }
        updateAvailableTools()
    }

    fun setServerEnabled(serverId: String, enabled: Boolean) {
        _servers.value = _servers.value.map { server ->
            if (server.id == serverId) server.copy(enabled = enabled) else server
        }
        updateAvailableTools()
    }

    /**
     * Connect to MCP server with proper initialization sequence
     */
    suspend fun connectServer(serverId: String): ConnectionResult {
        val server = _servers.value.find { it.id == serverId }
            ?: return ConnectionResult(false, "Server not found")

        return withContext(Dispatchers.IO) {
            try {
                updateConnectionState(serverId, ConnectionState.Connecting)

                val transport = createTransport(server)
                transports[serverId] = transport

                val protocolVersion = when (server.transportType) {
                    TransportType.HTTP_STREAMABLE -> "2025-03-26"
                    TransportType.HTTP_SSE -> "2024-11-05"
                    TransportType.STDIO -> "2025-03-26"
                }

                // For Legacy SSE: Start SSE stream FIRST to get endpoint
                if (server.transportType == TransportType.HTTP_SSE && transport is LegacySSETransport) {
                    val messageFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 64)
                    serverMessageFlows[serverId] = messageFlow.asSharedFlow()
                    transport.startSSEStream { data ->
                        scope.launch { messageFlow.emit(data) }
                    }

                    // Wait for endpoint from SSE
                    val endpointReceived = transport.waitForEndpoint()
                    if (!endpointReceived) {
                        updateConnectionState(serverId, ConnectionState.Error("Failed to receive endpoint from SSE"))
                        return@withContext ConnectionResult(false, "Failed to receive endpoint from SSE")
                    }
                }

                // Step 1: Send initialize request
                // M-07: 使用公共方法构建请求
                val initRequest = buildInitRequest(protocolVersion)

                val initResponse = sendRequest(transport, initRequest)

                // Step 2: Check for HTTP errors
                if (initResponse.status.value >= 400) {
                    val errorMsg = "HTTP ${initResponse.status.value}: ${initResponse.status.description}"

                    // Auto-retry with legacy SSE if using Streamable HTTP
                    if (server.transportType == TransportType.HTTP_STREAMABLE &&
                        initResponse.status.value in listOf(400, 404, 405)) {
                        transport.close()
                        transports.remove(serverId)

                        val legacyTransport = LegacySSETransport(server.url, authToken = server.authToken)
                        transports[serverId] = legacyTransport

                        // Start SSE first for legacy transport
                        val messageFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 64)
                        serverMessageFlows[serverId] = messageFlow.asSharedFlow()
                        legacyTransport.startSSEStream { data ->
                            scope.launch { messageFlow.emit(data) }
                        }

                        val endpointReceived = legacyTransport.waitForEndpoint()
                        if (!endpointReceived) {
                            updateConnectionState(serverId, ConnectionState.Error("Failed to receive endpoint from SSE"))
                            return@withContext ConnectionResult(false, "Failed to receive endpoint from SSE")
                        }

                        val retryResponse = sendRequest(legacyTransport, initRequest)
                        if (!retryResponse.status.isSuccess()) {
                            updateConnectionState(serverId, ConnectionState.Error(errorMsg))
                            return@withContext ConnectionResult(false, errorMsg)
                        }

                        return@withContext handleSuccessfulInit(serverId, legacyTransport, retryResponse)
                    }

                    updateConnectionState(serverId, ConnectionState.Error(errorMsg))
                    return@withContext ConnectionResult(false, errorMsg)
                }

                // Step 3: Update session ID for Streamable HTTP
                // Session ID can be in response header OR in response body
                // 只读取一次 body，避免流式响应无法重复读取
                val initBody = initResponse.bodyAsText()
                if (transport is StreamableHTTPTransport) {
                    // Try header first
                    initResponse.headers["Mcp-Session-Id"]?.let { sessionId ->
                        transport.updateSessionId(sessionId)
                    }
                    // Also check response body for sessionId
                    if (transport.getSessionId() == null && initBody.isNotBlank()) {
                        val sessionIdFromBody = extractSessionIdFromJSON(initBody)
                        sessionIdFromBody?.let { transport.updateSessionId(it) }
                    }
                }

                // Step 3.5: Parse server capabilities from init response
                if (initBody.isNotBlank()) {
                    val capabilities = parseServerCapabilities(initBody)
                    if (capabilities != null) {
                        serverCapabilities[serverId] = capabilities
                        Log.d(TAG, "Server $serverId capabilities: tools=${capabilities.tools != null}, resources=${capabilities.resources != null}")
                    }
                }

                // Step 4: Send initialized notification (after successful init)
                sendNotification(transport, MCPRequest(
                    jsonrpc = "2.0",
                    id = null,
                    method = "notifications/initialized",
                    params = null
                ))

                // Step 5: List tools (with pagination support)
                val tools = listToolsWithPagination(transport)

                // Step 6: Update server config with tools
                _servers.value = _servers.value.map { s ->
                    if (s.id == serverId) s.copy(tools = tools) else s
                }

                // Step 7: Start SSE stream for Streamable HTTP (after successful initialization)
                if (transport is StreamableHTTPTransport) {
                    val messageFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 64)
                    serverMessageFlows[serverId] = messageFlow.asSharedFlow()
                    transport.startSSEStream { data ->
                        scope.launch { messageFlow.emit(data) }
                    }
                }

                updateConnectionState(serverId, ConnectionState.Connected)
                updateAvailableTools()

                ConnectionResult(true, "Connected successfully")
            } catch (e: Exception) {
                // M-03: 连接失败时更新 lastConnectSuccess 为 false
                _servers.value = _servers.value.map { s ->
                    if (s.id == serverId) s.copy(
                        lastConnectSuccess = false,
                        lastConnectTime = System.currentTimeMillis()
                    ) else s
                }
                updateConnectionState(serverId, ConnectionState.Error(e.message ?: "Connection failed"))
                transports.remove(serverId)
                serverMessageFlows.remove(serverId)
                ConnectionResult(false, e.message ?: "Unknown error")
            }
        }
    }

    private suspend fun handleSuccessfulInit(
        serverId: String,
        transport: MCPTransport,
        response: HttpResponse
    ): ConnectionResult {
        // Parse server capabilities from init response
        val initBody = response.bodyAsText()
        if (initBody.isNotBlank()) {
            val capabilities = parseServerCapabilities(initBody)
            if (capabilities != null) {
                serverCapabilities[serverId] = capabilities
                Log.d(TAG, "Server $serverId capabilities (legacy): tools=${capabilities.tools != null}, resources=${capabilities.resources != null}")
            }
        }

        // Send initialized notification
        sendNotification(transport, MCPRequest(
            jsonrpc = "2.0",
            id = null,
            method = "notifications/initialized",
            params = null
        ))

        // List tools with pagination
        val tools = listToolsWithPagination(transport)
        _servers.value = _servers.value.map { s ->
            if (s.id == serverId) s.copy(tools = tools) else s
        }

        // Start SSE stream after successful init
        val messageFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 64)
        serverMessageFlows[serverId] = messageFlow.asSharedFlow()
        transport.startSSEStream { data ->
            scope.launch { messageFlow.emit(data) }
        }

        updateConnectionState(serverId, ConnectionState.Connected)
        updateAvailableTools()

        return ConnectionResult(true, "Connected successfully (legacy mode)")
    }

    private fun createTransport(server: MCPServerConfig): MCPTransport {
        return when (server.transportType) {
            TransportType.HTTP_STREAMABLE -> StreamableHTTPTransport(server.url, authToken = server.authToken)
            TransportType.HTTP_SSE -> LegacySSETransport(server.url, authToken = server.authToken)
            TransportType.STDIO -> throw IllegalArgumentException("STDIO transport not supported for remote servers")
        }
    }

    /**
     * List tools with pagination support
     */
    private suspend fun listToolsWithPagination(transport: MCPTransport): List<MCPTool> {
        val allTools = mutableListOf<MCPTool>()
        var cursor: String? = null

        do {
            val request = MCPRequest(
                jsonrpc = "2.0",
                id = generateId(),
                method = "tools/list",
                params = cursor?.let {
                    JsonObject().apply { addProperty("cursor", it) }
                }
            )

            val response = sendRequest(transport, request)
            val body = response.bodyAsText()

            // Handle empty response (204 No Content)
            if (body.isBlank()) {
                cursor = null
                continue
            }

            try {
                // Check if response is SSE format (data: {...})
                val jsonBody = parseSSEJSON(body)

                val mcpResponse = gson.fromJson(jsonBody, MCPResponse::class.java)
                val result = mcpResponse.result

                if (result != null) {
                    // Try to get tools array - result might be the array directly or contain "tools" field
                    val toolsArray = if (result.isJsonArray) {
                        result.asJsonArray
                    } else if (result.has("tools") && result.get("tools").isJsonArray) {
                        result.getAsJsonArray("tools")
                    } else {
                        null
                    }

                    toolsArray?.forEach { element ->
                        try {
                            val obj = element.asJsonObject
                            val toolName = obj.get("name")?.asString ?: generateId()
                            // 解析 _meta 字段中的 UI 引用
                            val metaObj = obj.get("_meta")?.takeIf { it.isJsonObject }?.asJsonObject
                            val uiRef = metaObj?.get("ui")?.takeIf { it.isJsonObject }?.asJsonObject
                            val resourceUri = uiRef?.get("resourceUri")?.asString
                            val meta = if (resourceUri != null) {
                                ToolMeta(ui = UIReference(resourceUri = resourceUri))
                            } else {
                                null
                            }

                            allTools.add(MCPTool(
                                id = toolName,  // ID 使用工具名，后续在 updateAvailableTools 中会加上 serverId 前缀
                                name = toolName,
                                description = obj.get("description")?.asString ?: "",
                                inputSchema = obj.getAsJsonObject("inputSchema") ?: JsonObject(),
                                outputSchema = obj.getAsJsonObject("outputSchema") ?: JsonObject(),
                                meta = meta
                            ))
                        } catch (e: Exception) {
                            // Skip malformed tool
                        }
                    }

                    // Get next cursor for pagination
                    cursor = if (result.has("nextCursor")) {
                        result.get("nextCursor")?.asString
                    } else {
                        null
                    }
                } else {
                    cursor = null
                }
            } catch (e: Exception) {
                break
            }
        } while (cursor != null)

        return allTools
    }

    fun disconnectServer(serverId: String) {
        transports.remove(serverId)?.close()
        serverMessageFlows.remove(serverId)
        serverCapabilities.remove(serverId)  // 清除能力缓存
        _connectionStates.value = _connectionStates.value - serverId
        updateAvailableTools()
    }

    fun disconnectAll() {
        transports.forEach { (_, transport) -> transport.close() }
        transports.clear()
        serverMessageFlows.clear()
        serverCapabilities.clear()  // 清除所有能力缓存
        _connectionStates.value = emptyMap()
        updateAvailableTools()
    }

    // M-06: 使用并发连接多个服务器，减少启动等待时间
    suspend fun connectAllEnabled() {
        val enabledServers = _servers.value.filter { it.enabled }
        enabledServers.map { server ->
            scope.async {
                if (_connectionStates.value[server.id] !is ConnectionState.Connected) {
                    connectServer(server.id)
                }
            }
        }.awaitAll()
    }

    fun toggleTool(toolName: String) {
        val current = _enabledTools.value.toMutableSet()
        if (toolName in current) current.remove(toolName) else current.add(toolName)
        _enabledTools.value = current
    }

    fun setToolEnabled(toolName: String, enabled: Boolean) {
        val current = _enabledTools.value.toMutableSet()
        if (enabled) current.add(toolName) else current.remove(toolName)
        _enabledTools.value = current
    }

    fun getEnabledToolDefinitions(): List<ToolDefinition> {
        return _availableTools.value
            .filter { it.enabled && _enabledTools.value.contains(it.tool.name) }
            .map { at ->
                // tool.id 格式为 "serverId:toolName"
                val serverId = at.tool.id.substringBefore(':')
                val serverName = _servers.value.find { it.id == serverId }?.name
                val enrichedDesc = if (serverName != null && at.tool.description.isNotBlank()) {
                    "[服务: ${serverName}] ${at.tool.description}"
                } else {
                    at.tool.description
                }
                val fd = at.tool.toFunctionDefinition()
                // 剥离 sessionId 参数：不让 LLM 感知这个内部实现细节
                // sessionId 由代码层自动追踪和注入，LLM 无需知道
                val cleanedParams = stripSessionId(fd.parameters)
                val cleanedFd = fd.copy(description = enrichedDesc, parameters = cleanedParams)
                ToolDefinition(type = "function", function = cleanedFd)
            }
    }

    /**
     * 从工具参数中剥离 sessionId（内部参数，不让 LLM 感知）
     */
    private fun stripSessionId(params: Map<String, Any>): Map<String, Any> {
        // 快速判断：如果参数中没有 sessionId，直接返回原始参数
        if (!containsSessionId(params)) return params

        val result = params.toMutableMap()

        @Suppress("UNCHECKED_CAST")
        val properties = result["properties"] as? Map<String, Any>
        if (properties?.containsKey("sessionId") == true) {
            val cleanedProps = properties.toMutableMap()
            cleanedProps.remove("sessionId")
            result["properties"] = cleanedProps.toMap()
        }

        @Suppress("UNCHECKED_CAST")
        val required = result["required"] as? List<String>
        if (required?.any { it == "sessionId" } == true) {
            result["required"] = required.filter { it != "sessionId" }
        }

        return result
    }

    /**
     * 检查工具参数中是否存在 sessionId
     */
    private fun containsSessionId(params: Map<String, Any>): Boolean {
        @Suppress("UNCHECKED_CAST")
        val properties = params["properties"] as? Map<String, Any>
        if (properties?.containsKey("sessionId") == true) return true

        @Suppress("UNCHECKED_CAST")
        val required = params["required"] as? List<String>
        return required?.any { it == "sessionId" } == true
    }

    suspend fun invokeTool(serverId: String, toolName: String, arguments: Map<String, Any?>): InvokeResult {
        // 检查是否有本地工具处理器
        localToolHandlers[serverId]?.let { handler ->
            return handler(toolName, arguments)
        }

        var transport = transports[serverId]

        // Auto-connect if server is not connected (for HTTP-streamable mode)
        if (transport == null) {
            android.util.Log.d("MCPManager", "Server $serverId not connected, attempting auto-connect...")
            val connectResult = connectServer(serverId)
            if (!connectResult.success) {
                return InvokeResult(false, null, "连接失败: ${connectResult.message}")
            }
            transport = transports[serverId]
            if (transport == null) {
                return InvokeResult(false, null, "Server not connected after auto-connect")
            }
        }

        // 优先使用存储的游戏级 sessionId（从上次工具结果 structuredContent._sessionId 中提取）
        // 这能覆盖 LLM 瞎编的 sessionId（如 "current_tetris_session"）
        val gameSessionId = gameSessions[serverId]
        val enrichedArguments = if (gameSessionId != null) {
            Log.d(TAG, "Injecting stored game sessionId for $serverId: $gameSessionId")
            arguments + ("sessionId" to gameSessionId)
        } else if (arguments.containsKey("sessionId")) {
            arguments
        } else {
            transport.getSessionId()?.let { arguments + ("sessionId" to it) } ?: arguments
        }

        return withContext(Dispatchers.IO) {
            try {
                val request = MCPRequest(
                    jsonrpc = "2.0",
                    id = generateId(),
                    method = "tools/call",
                    params = JsonObject().apply {
                        addProperty("name", toolName)
                        add("arguments", gson.toJsonTree(enrichedArguments))
                    }
                )

                val response = sendRequest(transport, request)
                Log.d(TAG, "invokeTool[$toolName] HTTP status=${response.status}")

                // 流式阈值：超过 1MB 使用流式处理，避免 OOM
                val streamingThreshold = 1 * 1024 * 1024L  // 1MB
                val contentLength = response.headers["Content-Length"]?.toLongOrNull() ?: -1L

                val body = if (contentLength > streamingThreshold || contentLength == -1L) {
                    // 大响应或未知大小：流式读取到临时文件
                    Log.d(TAG, "Large response detected, using streaming read for tool=$toolName")
                    readBodyWithStreaming(response, streamingThreshold)
                } else {
                    // 小响应：直接读取
                    response.bodyAsText()
                }

                Log.d(TAG, "invokeTool[$toolName] rawBody(${body.length}chars): ${body.take(2000)}")

                // Handle empty response (204 No Content)
                if (body.isBlank()) {
                    Log.w(TAG, "invokeTool[$toolName] body is blank, returning null result")
                    return@withContext InvokeResult(true, null, null)
                }

                // Parse SSE JSON if needed
                val jsonBody = parseSSEJSON(body)
                if (jsonBody != body) {
                    Log.d(TAG, "invokeTool[$toolName] parsedSSE(${jsonBody.length}chars): ${jsonBody.take(2000)}")
                }

                val mcpResponse = gson.fromJson(jsonBody, MCPResponse::class.java)
                Log.d(TAG, "invokeTool[$toolName] parsed: error=${mcpResponse.error}, result=${mcpResponse.result?.toString()?.take(500)}")

                if (mcpResponse.error != null) {
                    InvokeResult(false, null, mcpResponse.error.message)
                } else {
                    InvokeResult(true, mcpResponse.result, null)
                }
            } catch (e: Exception) {
                InvokeResult(false, null, e.message)
            }
        }.also { result ->
            // 从成功调用的结果中提取游戏级 sessionId
            if (result.success && result.result != null) {
                extractGameSessionId(serverId, result.result)
            }
        }
    }

    suspend fun refreshAllTools() {
        _servers.value.filter { server ->
            server.enabled && _connectionStates.value[server.id] is ConnectionState.Connected
        }.forEach { server ->
            val transport = transports[server.id]
            if (transport != null) {
                try {
                    val tools = listToolsWithPagination(transport)
                    _servers.value = _servers.value.map { s ->
                        if (s.id == server.id) s.copy(tools = tools) else s
                    }
                } catch (e: Exception) {
                    // Ignore errors during refresh
                }
            }
        }
        updateAvailableTools()
    }

    fun getServerMessageFlow(serverId: String): SharedFlow<String>? {
        return serverMessageFlows[serverId]
    }

    private suspend fun sendRequest(transport: MCPTransport, request: MCPRequest): HttpResponse {
        return transport.sendRequest(gson.toJson(request))
    }

    private suspend fun sendNotification(transport: MCPTransport, notification: MCPRequest): Boolean {
        return transport.sendNotification(gson.toJson(notification))
    }

    /**
     * 流式读取响应体，避免大响应导致 OOM
     *
     * 策略：
     * 1. 分块读取响应流
     * 2. 写入临时文件
     * 3. 从文件读取完整内容
     * 4. 删除临时文件
     */
    private suspend fun readBodyWithStreaming(response: HttpResponse, threshold: Long): String {
        return withContext(Dispatchers.IO) {
            val tempFile = java.io.File.createTempFile("mcp_response_", ".tmp")

            try {
                // 流式写入临时文件
                response.bodyAsChannel().apply {
                    val buffer = java.nio.ByteBuffer.allocate(64 * 1024)  // 64KB 缓冲区
                    java.nio.channels.FileChannel.open(
                        tempFile.toPath(),
                        java.nio.file.StandardOpenOption.WRITE,
                        java.nio.file.StandardOpenOption.CREATE
                    ).use { fileChannel ->
                        while (!isClosedForRead) {
                            val bytesRead = readAvailable(buffer)
                            if (bytesRead == -1) break
                            buffer.flip()
                            fileChannel.write(buffer)
                            buffer.clear()

                            // 检查文件大小限制（100MB 硬限制）
                            if (tempFile.length() > 100 * 1024 * 1024) {
                                throw IllegalStateException("响应超过 100MB 限制")
                            }
                        }
                    }
                }

                Log.d(TAG, "Streamed response to temp file: ${tempFile.length() / 1024}KB")

                // 从文件读取（仍然需要完整字符串用于 JSON 解析）
                // 但此时内存是逐步分配的，不会一次性分配巨大数组
                tempFile.readText()
            } finally {
                // 清理临时文件
                tempFile.delete()
            }
        }
    }

    /**
     * Parse JSON from SSE data format
     * SSE format: data: {"jsonrpc": "2.0", "id": "1", "result": {...}}\n\n
     */
    private fun parseSSEJSON(body: String): String {
        val trimmed = body.trim()

        // 已经是纯 JSON
        if (trimmed.startsWith("{")) return trimmed

        // SSE 格式：收集所有 data: 行，找第一个完整 JSON 对象
        val lines = trimmed.split("\n")
        val dataBuffer = StringBuilder()
        for (line in lines) {
            when {
                line.startsWith("data:") -> {
                    val content = line.substringAfter("data:").trim()
                    if (content == "[DONE]") continue
                    dataBuffer.append(content)
                    // 尝试解析累积的内容
                    val candidate = dataBuffer.toString().trim()
                    if (candidate.startsWith("{") && isValidJson(candidate)) {
                        return candidate
                    }
                }
                line.isEmpty() -> {
                    // 事件边界，重置缓冲
                    dataBuffer.clear()
                }
            }
        }

        // 如果缓冲区有内容，尝试解析
        val candidate = dataBuffer.toString().trim()
        if (candidate.startsWith("{") && isValidJson(candidate)) {
            return candidate
        }

        return trimmed
    }

    private fun isValidJson(s: String): Boolean {
        return try {
            gson.fromJson(s, JsonObject::class.java)
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Extract session ID from JSON response body
     * Session ID might be in result.sessionId or in the root
     */
    private fun extractSessionIdFromJSON(body: String): String? {
        return try {
            val json = gson.fromJson(body, JsonObject::class.java)
            // Try result.sessionId first
            val result = json.getAsJsonObject("result")
            if (result != null && result.has("sessionId")) {
                return result.get("sessionId")?.asString
            }
            // Try root level sessionId
            if (json.has("sessionId")) {
                return json.get("sessionId")?.asString
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    private fun updateAvailableTools() {
        val tools = mutableListOf<MCPToolWithEnabled>()

        // 使用服务器配置，增加 lastConnectSuccess 检查
        _servers.value.filter { server ->
            server.enabled &&
            server.tools.isNotEmpty() &&
            server.lastConnectSuccess  // 只注入连接成功的服务器工具
        }.forEach { server ->
            server.tools.forEach { tool ->
                // M-04: 使用 serverId:toolName 作为唯一标识符，避免跨服务器同名工具冲突
                val uniqueId = "${server.id}:${tool.name}"
                val existingIndex = tools.indexOfFirst { it.tool.id == uniqueId }
                if (existingIndex >= 0) {
                    // 已存在相同唯一 ID 的工具，更新它
                    tools[existingIndex] = MCPToolWithEnabled(tool.copy(id = uniqueId), tools[existingIndex].enabled)
                } else {
                    // 检查是否有同名工具来自不同服务器
                    val sameNameIndex = tools.indexOfFirst { it.tool.name == tool.name }
                    if (sameNameIndex >= 0) {
                        // M-04: 记录冲突警告，保留两个工具（使用唯一 ID 区分）
                        Log.w(TAG, "Tool name conflict: '${tool.name}' exists in multiple servers. Using unique IDs to distinguish.")
                    }
                    // 添加新工具，使用唯一 ID
                    tools.add(MCPToolWithEnabled(tool.copy(id = uniqueId), true))
                }
            }
        }

        val currentEnabled = _enabledTools.value.toMutableSet()
        // If empty (first load), initialize with all available tool names
        if (currentEnabled.isEmpty() && tools.isNotEmpty()) {
            currentEnabled.addAll(tools.map { it.tool.name })
        } else {
            currentEnabled.retainAll(tools.map { it.tool.name }.toSet())
        }
        _enabledTools.value = currentEnabled

        _availableTools.value = tools
    }

    /**
     * 轻量级连接探测
     * 只做 initialize 握手，不修改全局状态，线程安全
     */
    suspend fun testConnection(server: MCPServerConfig): ConnectionTestResult {
        return withContext(Dispatchers.IO) {
            var transport: MCPTransport? = null
            try {
                transport = createTransport(server)

                val protocolVersion = when (server.transportType) {
                    TransportType.HTTP_STREAMABLE -> "2025-03-26"
                    TransportType.HTTP_SSE -> "2024-11-05"
                    TransportType.STDIO -> "2025-03-26"
                }

                // For Legacy SSE: Start SSE stream FIRST
                if (server.transportType == TransportType.HTTP_SSE && transport is LegacySSETransport) {
                    transport.startSSEStream { }
                    val endpointReceived = transport.waitForEndpoint()
                    if (!endpointReceived) {
                        return@withContext ConnectionTestResult(false, "Failed to receive endpoint from SSE")
                    }
                }

                // Send initialize request only
                // M-07: 使用公共方法构建请求
                val initRequest = buildInitRequest(protocolVersion)

                val response = sendRequest(transport, initRequest)

                if (response.status.value >= 400) {
                    return@withContext ConnectionTestResult(false, "HTTP ${response.status.value}")
                }

                ConnectionTestResult(true, "Connected")
            } catch (e: Exception) {
                ConnectionTestResult(false, e.message ?: "Unknown error")
            } finally {
                transport?.close()
            }
        }
    }

    /**
     * Connect to server, fetch tools, then disconnect
     * Used for one-time tool fetching
     */
    suspend fun connectAndFetchTools(serverId: String): ToolFetchResult {
        val server = _servers.value.find { it.id == serverId }
            ?: return ToolFetchResult(false, "Server not found", 0)

        return withContext(Dispatchers.IO) {
            try {
                updateConnectionState(serverId, ConnectionState.Connecting)

                val transport = createTransport(server)
                transports[serverId] = transport

                val protocolVersion = when (server.transportType) {
                    TransportType.HTTP_STREAMABLE -> "2025-03-26"
                    TransportType.HTTP_SSE -> "2024-11-05"
                    TransportType.STDIO -> "2025-03-26"
                }

                // For Legacy SSE: Start SSE stream FIRST to get endpoint
                if (server.transportType == TransportType.HTTP_SSE && transport is LegacySSETransport) {
                    val messageFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 64)
                    serverMessageFlows[serverId] = messageFlow.asSharedFlow()
                    transport.startSSEStream { data ->
                        scope.launch { messageFlow.emit(data) }
                    }

                    val endpointReceived = transport.waitForEndpoint()
                    if (!endpointReceived) {
                        updateConnectionState(serverId, ConnectionState.Error("Failed to receive endpoint from SSE"))
                        return@withContext ToolFetchResult(false, "Failed to receive endpoint from SSE", 0)
                    }
                }

                // Step 1: Send initialize request
                // M-07: 使用公共方法构建请求
                val initRequest = buildInitRequest(protocolVersion)

                val initResponse = sendRequest(transport, initRequest)

                if (initResponse.status.value >= 400) {
                    val errorMsg = "HTTP ${initResponse.status.value}: ${initResponse.status.description}"
                    updateConnectionState(serverId, ConnectionState.Error(errorMsg))
                    return@withContext ToolFetchResult(false, errorMsg, 0)
                }

                // Update session ID for Streamable HTTP
                if (transport is StreamableHTTPTransport) {
                    initResponse.headers["Mcp-Session-Id"]?.let { sessionId ->
                        transport.updateSessionId(sessionId)
                    }
                }

                // Step 2: Send initialized notification
                sendNotification(transport, MCPRequest(
                    jsonrpc = "2.0",
                    id = null,
                    method = "notifications/initialized",
                    params = null
                ))

                // Step 3: List tools
                val tools = listToolsWithPagination(transport)

                // Step 4: Update server config with tools
                _servers.value = _servers.value.map { s ->
                    if (s.id == serverId) s.copy(tools = tools) else s
                }

                // Step 5: Update available tools
                updateAvailableTools()

                // Step 6: Disconnect (cleanup)
                disconnectServer(serverId)

                // 注意：不设置 Connected 状态，因为已经 disconnect
                // disconnectServer 已经清除了状态，保持 Disconnected（无状态）
                ToolFetchResult(true, "Tools fetched successfully", tools.size)
            } catch (e: Exception) {
                updateConnectionState(serverId, ConnectionState.Error(e.message ?: "Unknown error"))
                disconnectServer(serverId)
                ToolFetchResult(false, e.message ?: "Unknown error", 0)
            }
        }
    }

    /**
     * Update server config with tools (called after fetching tools)
     */
    fun updateServerWithTools(serverId: String, tools: List<MCPTool>) {
        _servers.value = _servers.value.map { server ->
            if (server.id == serverId) server.copy(tools = tools) else server
        }
        updateAvailableTools()
    }

    /**
     * Update connection state (exposed for external use)
     */
    fun updateConnectionState(serverId: String, state: ConnectionState) {
        _connectionStates.value += (serverId to state)
    }

    private fun generateId(): String = UUID.randomUUID().toString()

    // M-07: 提取公共方法，避免 initialize 请求四处重复
    private fun buildInitRequest(protocolVersion: String): MCPRequest = MCPRequest(
        jsonrpc = "2.0",
        id = generateId(),
        method = "initialize",
        params = JsonObject().apply {
            addProperty("protocolVersion", protocolVersion)
            add("clientInfo", JsonObject().apply {
                addProperty("name", "ai-chat-android")
                addProperty("version", "1.0.0")
            })
            // 客户端能力声明（必需）
            add("capabilities", JsonObject())
        }
    )

    fun onCleared() {
        scope.cancel()
        disconnectAll()
        uiCache.onCleared()
    }

    /**
     * Fetch UI resource from MCP server（使用缓存，支持多实例）
     *
     * 对于无状态 MCP 服务器，需要在同一请求中完成初始化和资源读取。
     * 使用 JSON-RPC 批量请求或顺序请求。
     *
     * @param serverId MCP server ID
     * @param uri UI resource URI (e.g., ui://server-id/resource-id)
     * @param instanceId 实例 ID（可选，用于区分同一 App 的多个实例）
     * @return UIResource or null if failed
     */
    suspend fun fetchUIResource(serverId: String, uri: String, instanceId: String? = null): UIResource? {
        val key = uiCache.generateKey(serverId, uri, instanceId)
        Log.d(TAG, "fetchUIResource: key=$key, checking cache...")
        return uiCache.getOrLoad(key) {
            Log.d(TAG, "fetchUIResource: cache miss, fetching from server...")
            fetchUIResourceFromServer(serverId, uri)
        }.also { resource ->
            Log.d(TAG, "fetchUIResource: result=${if (resource != null) "success, text length=${resource.text?.length ?: 0}" else "null"}")
        }
    }

    /**
     * 强制刷新 UI 资源（跳过缓存，支持多实例）
     *
     * @param serverId MCP server ID
     * @param uri UI resource URI
     * @param instanceId 实例 ID（可选，用于区分同一 App 的多个实例）
     * @return UIResource or null if failed
     */
    suspend fun refreshUIResource(serverId: String, uri: String, instanceId: String? = null): UIResource? {
        val key = uiCache.generateKey(serverId, uri, instanceId)
        return uiCache.refresh(key) {
            fetchUIResourceFromServer(serverId, uri)
        }
    }

    /**
     * 从服务器获取 UI 资源（实际网络请求）
     * M-08: 优先复用已有连接，避免重复握手
     *
     * @param serverId MCP server ID
     * @param uri UI resource URI
     * @return UIResource or null if failed
     */
    private suspend fun fetchUIResourceFromServer(serverId: String, uri: String): UIResource? {
        val server = _servers.value.find { it.id == serverId }
        if (server == null) {
            Log.e(TAG, "fetchUIResource: Server $serverId not found")
            return null
        }

        // M-08: 优先复用已有 Transport
        val existingTransport = transports[serverId]
        if (existingTransport != null) {
            Log.d(TAG, "fetchUIResource: Reusing existing transport for $serverId")
            return fetchUIResourceWithTransport(existingTransport, server, uri)
        }

        // 创建临时传输进行请求（无状态模式需要每次都初始化）
        return withContext(Dispatchers.IO) {
            var transport: MCPTransport? = null
            try {
                // 创建新的传输
                transport = when (server.transportType) {
                    TransportType.HTTP_STREAMABLE -> StreamableHTTPTransport(server.url, authToken = server.authToken)
                    TransportType.HTTP_SSE -> LegacySSETransport(server.url, authToken = server.authToken)
                    TransportType.STDIO -> return@withContext null
                }

                val protocolVersion = when (server.transportType) {
                    TransportType.HTTP_STREAMABLE -> "2025-03-26"
                    TransportType.HTTP_SSE -> "2024-11-05"
                    TransportType.STDIO -> "2025-03-26"
                }

                // 对于 Legacy SSE，需要先启动 SSE 流
                if (server.transportType == TransportType.HTTP_SSE && transport is LegacySSETransport) {
                    transport.startSSEStream { }
                    val endpointReceived = transport.waitForEndpoint()
                    if (!endpointReceived) {
                        Log.e(TAG, "fetchUIResource: Failed to receive endpoint from SSE")
                        return@withContext null
                    }
                }

                fetchUIResourceWithTransport(transport, server, uri, protocolVersion)
            } catch (e: Exception) {
                Log.e(TAG, "fetchUIResource: Exception", e)
                null
            } finally {
                // 只有临时创建的 transport 才需要关闭
                transport?.close()
            }
        }
    }

    /**
     * 使用指定 Transport 获取 UI 资源
     * M-08: 提取公共逻辑，支持复用已有连接
     */
    private suspend fun fetchUIResourceWithTransport(
        transport: MCPTransport,
        server: MCPServerConfig,
        uri: String,
        protocolVersion: String = when (server.transportType) {
            TransportType.HTTP_STREAMABLE -> "2025-03-26"
            TransportType.HTTP_SSE -> "2024-11-05"
            TransportType.STDIO -> "2025-03-26"
        }
    ): UIResource? {
        return withContext(Dispatchers.IO) {
            try {
                // Step 1: 发送初始化请求
                val initRequest = buildInitRequest(protocolVersion)

                Log.d(TAG, "fetchUIResource: Sending init request to ${server.url}")
                Log.d(TAG, "fetchUIResource: Init request body: ${gson.toJson(initRequest)}")

                val initResponse = sendRequest(transport, initRequest)
                Log.d(TAG, "fetchUIResource: Init response status: ${initResponse.status.value}")
                if (initResponse.status.value >= 400) {
                    val errorBody = initResponse.bodyAsText()
                    Log.e(TAG, "fetchUIResource: Init failed with HTTP ${initResponse.status.value}, body: $errorBody")
                    return@withContext null
                }

                // 解析初始化响应中的能力
                val initBody = initResponse.bodyAsText()
                Log.d(TAG, "fetchUIResource init response body: $initBody")

                if (initBody.isNotBlank()) {
                    val capabilities = parseServerCapabilities(initBody)
                    Log.d(TAG, "fetchUIResource parsed capabilities: $capabilities")
                    // 只有明确解析成功且没有 resources 时才拒绝
                    // 解析失败（capabilities == null）时继续尝试
                    if (capabilities != null && capabilities.resources == null) {
                        Log.e(TAG, "fetchUIResource: Server does not support resources capability")
                        return@withContext null
                    }
                }

                // Step 2: 发送 initialized 通知
                sendNotification(transport, MCPRequest(
                    jsonrpc = "2.0",
                    id = null,
                    method = "notifications/initialized",
                    params = null
                ))

                // Step 3: 发送 resources/read 请求
                val resourceRequest = MCPRequest(
                    jsonrpc = "2.0",
                    id = generateId(),
                    method = "resources/read",
                    params = JsonObject().apply {
                        addProperty("uri", uri)
                    }
                )

                val response = sendRequest(transport, resourceRequest)
                val body = response.bodyAsText()

                if (body.isBlank()) return@withContext null

                val jsonBody = parseSSEJSON(body)
                val mcpResponse = gson.fromJson(jsonBody, MCPResponse::class.java)

                if (mcpResponse.error != null) {
                    Log.e(TAG, "fetchUIResource error: code=${mcpResponse.error.code}, message=${mcpResponse.error.message}")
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
                Log.e(TAG, "fetchUIResource failed", e)
                null
            }
        }
    }

    /**
     * Parse server capabilities from initialize response
     */
    private fun parseServerCapabilities(responseBody: String): ServerCapabilities? {
        return try {
            val jsonBody = parseSSEJSON(responseBody)
            val mcpResponse = gson.fromJson(jsonBody, MCPResponse::class.java)
            val result = mcpResponse.result ?: return null

            val capabilitiesObj = result.getAsJsonObject("capabilities") ?: return null

            val toolsCap = capabilitiesObj.getAsJsonObject("tools")?.let {
                ToolsCapability(listChanged = it.get("listChanged")?.asBoolean ?: false)
            }

            val resourcesCap = capabilitiesObj.getAsJsonObject("resources")?.let {
                ResourcesCapability(
                    subscribe = it.get("subscribe")?.asBoolean ?: false,
                    listChanged = it.get("listChanged")?.asBoolean ?: false
                )
            }

            val promptsCap = capabilitiesObj.getAsJsonObject("prompts")?.let {
                PromptsCapability(listChanged = it.get("listChanged")?.asBoolean ?: false)
            }

            val loggingCap = capabilitiesObj.getAsJsonObject("logging")?.let {
                LoggingCapability()
            }

            ServerCapabilities(
                tools = toolsCap,
                resources = resourcesCap,
                prompts = promptsCap,
                logging = loggingCap
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse server capabilities", e)
            null
        }
    }

    /**
     * Get server capabilities
     */
    fun getServerCapabilities(serverId: String): ServerCapabilities? {
        return serverCapabilities[serverId]
    }

    /**
     * Check if server supports resources
     */
    fun supportsResources(serverId: String): Boolean {
        return serverCapabilities[serverId]?.resources != null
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

    /**
     * Get server name by server ID
     * @param serverId Server ID
     * @return Server name or null if not found
     */
    fun getServerNameById(serverId: String): String? {
        return _servers.value.find { it.id == serverId }?.name
    }

    /**
     * 获取指定服务器的当前 sessionId
     * @param serverId Server ID
     * @return Session ID or null if not connected
     */
    fun getSessionId(serverId: String): String? {
        return transports[serverId]?.getSessionId()
    }

    /**
     * 获取 MCP 服务会话上下文文本（用于注入 system prompt）
     * 返回格式如：
     * 【当前已连接的 MCP 服务】
     * - Tetris（已连接）
     * - gomoku（已连接）
     */
    fun getServerSessionContext(): String {
        val connectedServers = _servers.value.filter { server ->
            server.enabled && server.lastConnectSuccess && server.tools.isNotEmpty()
        }
        if (connectedServers.isEmpty()) return ""

        return buildString {
            appendLine("【当前可用的 MCP 服务】")
            connectedServers.forEach { server ->
                appendLine("- ${server.name}（已连接）")
            }
            append("你可以调用上述服务的工具来帮助用户。")
        }
    }

    /**
     * 从工具结果中提取游戏级 sessionId，依次检查：
     * 1. structuredContent._sessionId（首选，MCP Apps 标准位置）
     * 2. result 根级 sessionId 字段
     * 3. content[] 数组中 text 块解析为 JSON 后的 sessionId 字段
     * 存储后用于同一服务器的后续工具调用自动注入
     */
    private fun extractGameSessionId(serverId: String, result: JsonObject) {
        try {
            // 1. structuredContent._sessionId（标准位置）
            val fromStructured = result.getAsJsonObject("structuredContent")
                ?.get("_sessionId")?.asString
            if (!fromStructured.isNullOrBlank()) {
                gameSessions[serverId] = fromStructured
                Log.d(TAG, "Stored game sessionId (structuredContent) for server=$serverId: $fromStructured")
                return
            }

            // 2. result 根级 sessionId
            val fromRoot = result.get("sessionId")?.asString
            if (!fromRoot.isNullOrBlank()) {
                gameSessions[serverId] = fromRoot
                Log.d(TAG, "Stored game sessionId (root) for server=$serverId: $fromRoot")
                return
            }

            // 3. content[] text 块中解析 JSON 的 sessionId
            val contentArray = result.getAsJsonArray("content")
            if (contentArray != null) {
                for (element in contentArray) {
                    val obj = element?.asJsonObject ?: continue
                    if (obj.get("type")?.asString != "text") continue
                    val text = obj.get("text")?.asString ?: continue
                    try {
                        val parsed = gson.fromJson(text, JsonObject::class.java)
                        val fromContent = parsed?.get("sessionId")?.asString
                        if (!fromContent.isNullOrBlank()) {
                            gameSessions[serverId] = fromContent
                            Log.d(TAG, "Stored game sessionId (content text) for server=$serverId: $fromContent")
                            return
                        }
                    } catch (_: Exception) {
                        // text 不是有效 JSON，跳过
                    }
                }
            }
        } catch (e: Exception) {
            // 不是所有工具结果都有 sessionId，忽略解析错误
        }
    }
}
