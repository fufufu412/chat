package com.example.chat.core.protocol

import android.util.Log
import com.example.chat.core.protocol.local.LocalMCPServer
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
 *
 * 协议兼容性修复清单：
 * FIX-1  版本协商：从 initialize 响应解析 result.protocolVersion，
 *         写回 transport 和 MCPServerConfig.negotiatedProtocolVersion，
 *         后续请求头统一用协商版本
 * FIX-2  InvokeResult 透传 structuredContent（2025-11-25 新字段）
 * FIX-3  Session ID 应用层参数与传输层 header 解耦；
 *         invokeTool 不再把 HTTP sessionId 注入到 tools/call arguments
 * FIX-4  parseSSEJSON 多行 data: 拼接已在 Transport 层修复；
 *         Manager 层只负责解析最终 JSON
 * FIX-5  降级后持久化 transportType，避免重连再走一轮 HTTP_STREAMABLE 失败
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

    private val serverCapabilities = ConcurrentHashMap<String, ServerCapabilities>()

    private val localToolHandlers = ConcurrentHashMap<String, suspend (toolName: String, arguments: Map<String, Any?>) -> InvokeResult>()

    /** 进程内 MCP Server 注册表（让本地工具复用 MCP App 渲染管线）。
     *  阶段 4 Layer 2：依赖 [McpServerBoundary] 接口，未来 RemoteMCPServer 同样实现 */
    private val localMCPServers = ConcurrentHashMap<String, McpServerBoundary>()

    // 游戏级 sessionId 缓存（应用层状态，与 HTTP transport session 无关）
    private val gameSessions = ConcurrentHashMap<String, String>()

    val uiCache = MCPAppsUICache()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    companion object {
        private const val TAG = "MCPManager"
        private const val RECONNECT_DELAY_MS = 5_000L
        private const val MAX_RECONNECT_ATTEMPTS = 3
    }

    fun loadServers(serverConfigs: List<MCPServerConfig>) {
        _servers.value = serverConfigs
        updateAvailableTools()
    }

    fun registerLocalToolHandler(
        serverId: String,
        handler: suspend (toolName: String, arguments: Map<String, Any?>) -> InvokeResult
    ) {
        localToolHandlers[serverId] = handler
        _connectionStates.value += (serverId to ConnectionState.Connected)
    }

    fun unregisterLocalToolHandler(serverId: String) {
        localToolHandlers.remove(serverId)
        _connectionStates.value -= serverId
    }

    /**
     * 注册一个进程内 MCP Server（如 [LocalMCPServer]）。
     *
     * 副作用：
     * 1. 把 server 实例存入 [localMCPServers]，使 [getToolByName] / [getServerNameById] / [fetchUIResource] 可识别
     * 2. 自动注册 invocation handler（复用 [registerLocalToolHandler] 通道），无需调用方再接线
     * 3. 工具元数据合并到 [availableTools]（uniqueId 形式："<serverId>:<toolName>"）
     * 4. 连接状态设为 [ConnectionState.Connected]（本地无需握手）
     */
    fun registerLocalMCPServer(server: McpServerBoundary) {
        localMCPServers[server.serverId] = server
        registerLocalToolHandler(server.serverId) { toolName, args ->
            server.invokeTool(toolName, args)
        }
        // 把工具合并到 availableTools
        val current = _availableTools.value.toMutableList()
        server.getToolDefinitions().forEach { tool ->
            val uniqueId = "${server.serverId}:${tool.name}"
            val idx = current.indexOfFirst { it.tool.id == uniqueId }
            if (idx >= 0) {
                current[idx] = MCPToolWithEnabled(tool.copy(id = uniqueId), current[idx].enabled)
            } else {
                current.add(MCPToolWithEnabled(tool.copy(id = uniqueId), true))
            }
        }
        _availableTools.value = current
        // 若当前没有任何显式启用/禁用记录，默认启用本地工具（与 updateAvailableTools 行为一致）
        if (_enabledTools.value.isEmpty()) {
            _enabledTools.value = server.getToolDefinitions().map { it.name }.toSet()
        }
        Log.d(TAG, "registerLocalMCPServer: ${server.serverId}, ${server.getToolDefinitions().size} tools registered")
    }

    fun unregisterLocalMCPServer(serverId: String) {
        localMCPServers.remove(serverId)
        unregisterLocalToolHandler(serverId)
        val removedPrefix = "$serverId:"
        _availableTools.value = _availableTools.value.filter { !it.tool.id.startsWith(removedPrefix) }
    }

    fun addServer(config: MCPServerConfig) {
        _servers.value += config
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

                // Legacy SSE: 先建立 SSE 长连接获取 endpoint
                if (server.transportType == TransportType.HTTP_SSE && transport is LegacySSETransport) {
                    val messageFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 64)
                    serverMessageFlows[serverId] = messageFlow.asSharedFlow()
                    transport.startSSEStream { data ->
                        scope.launch { messageFlow.emit(data) }
                    }

                    val endpointReceived = transport.waitForEndpoint()
                    if (!endpointReceived) {
                        updateConnectionState(serverId, ConnectionState.Error("Failed to receive endpoint from SSE"))
                        return@withContext ConnectionResult(false, "Failed to receive endpoint from SSE")
                    }
                }

                // Step 1: initialize 握手
                val initRequest = buildInitRequest(server.protocolVersion)
                val initResponse = sendRequest(transport, initRequest)

                // Step 2: HTTP 层错误处理 + 自动降级
                if (initResponse.status.value >= 400) {
                    val errorMsg = "HTTP ${initResponse.status.value}: ${initResponse.status.description}"

                    // HTTP_STREAMABLE 遇到 400/404/405 时降级到 LegacySSE
                    if (server.transportType == TransportType.HTTP_STREAMABLE &&
                        initResponse.status.value in listOf(400, 404, 405)) {
                        transport.close()
                        transports.remove(serverId)

                        val legacyTransport = LegacySSETransport(server.url, authToken = server.authToken)
                        transports[serverId] = legacyTransport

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

                        // 重新用 Legacy SSE 的版本号握手
                        val legacyInitRequest = buildInitRequest("2024-11-05")
                        val retryResponse = sendRequest(legacyTransport, legacyInitRequest)
                        if (!retryResponse.status.isSuccess()) {
                            updateConnectionState(serverId, ConnectionState.Error(errorMsg))
                            return@withContext ConnectionResult(false, errorMsg)
                        }

                        // FIX-5: 降级成功后持久化 transportType，避免重连再走无效的 HTTP_STREAMABLE 尝试
                        _servers.value = _servers.value.map { s ->
                            if (s.id == serverId) s.copy(transportType = TransportType.HTTP_SSE) else s
                        }

                        return@withContext handleSuccessfulInit(serverId, legacyTransport, retryResponse)
                    }

                    updateConnectionState(serverId, ConnectionState.Error(errorMsg))
                    return@withContext ConnectionResult(false, errorMsg)
                }

                // Step 3: 读取响应体（只读一次避免流式响应重复读）
                val initBody = initResponse.bodyAsText()

                // Step 3a: Streamable HTTP 提取 session ID
                if (transport is StreamableHTTPTransport) {
                    // FIX-1: 优先从规范头 "MCP-Session-Id" 读，兼容旧 "Mcp-Session-Id"
                    val sessionId = initResponse.headers["MCP-Session-Id"]
                        ?: initResponse.headers["Mcp-Session-Id"]
                        ?: if (initBody.isNotBlank()) extractSessionIdFromJSON(initBody) else null
                    sessionId?.let { transport.updateSessionId(it) }
                }

                // Step 3b: FIX-1 版本协商——从响应解析服务端实际使用的版本并写回 transport
                if (initBody.isNotBlank()) {
                    val negotiated = parseNegotiatedVersion(initBody)
                    if (negotiated != null) {
                        transport.updateProtocolVersion(negotiated)
                        _servers.value = _servers.value.map { s ->
                            if (s.id == serverId) s.copy(negotiatedProtocolVersion = negotiated) else s
                        }
                        Log.d(TAG, "Server $serverId negotiated protocol version: $negotiated")
                    }
                }

                // Step 3c: 解析服务端能力
                if (initBody.isNotBlank()) {
                    val capabilities = parseServerCapabilities(initBody)
                    if (capabilities != null) {
                        serverCapabilities[serverId] = capabilities
                        Log.d(TAG, "Server $serverId capabilities: tools=${capabilities.tools != null}, resources=${capabilities.resources != null}")
                    }
                }

                // Step 4: notifications/initialized
                sendNotification(transport, MCPRequest(
                    jsonrpc = "2.0",
                    id = null,
                    method = "notifications/initialized",
                    params = null
                ))

                // Step 5: 列举工具（支持分页）
                val tools = listToolsWithPagination(transport)

                // Step 6: 更新服务器配置
                _servers.value = _servers.value.map { s ->
                    if (s.id == serverId) s.copy(tools = tools) else s
                }

                // Step 7: 启动 SSE 推送流（Streamable HTTP 握手成功后）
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
        val initBody = response.bodyAsText()

        if (initBody.isNotBlank()) {
            // FIX-1: 版本协商
            val negotiated = parseNegotiatedVersion(initBody)
            if (negotiated != null) {
                transport.updateProtocolVersion(negotiated)
                _servers.value = _servers.value.map { s ->
                    if (s.id == serverId) s.copy(negotiatedProtocolVersion = negotiated) else s
                }
            }

            val capabilities = parseServerCapabilities(initBody)
            if (capabilities != null) {
                serverCapabilities[serverId] = capabilities
                Log.d(TAG, "Server $serverId capabilities (legacy): tools=${capabilities.tools != null}")
            }
        }

        sendNotification(transport, MCPRequest(
            jsonrpc = "2.0",
            id = null,
            method = "notifications/initialized",
            params = null
        ))

        val tools = listToolsWithPagination(transport)
        _servers.value = _servers.value.map { s ->
            if (s.id == serverId) s.copy(tools = tools) else s
        }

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
            TransportType.HTTP_STREAMABLE -> StreamableHTTPTransport(
                server.url,
                // 使用 effectiveProtocolVersion：有协商结果用协商结果，否则用声明版本
                protocolVersion = server.effectiveProtocolVersion,
                authToken = server.authToken
            )
            TransportType.HTTP_SSE -> LegacySSETransport(
                server.url,
                protocolVersion = server.effectiveProtocolVersion,
                authToken = server.authToken
            )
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

            if (body.isBlank()) {
                cursor = null
                continue
            }

            try {
                val jsonBody = parseSSEJSON(body)
                val mcpResponse = gson.fromJson(jsonBody, MCPResponse::class.java)
                val result = mcpResponse.result

                if (result != null) {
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
                            val metaObj = obj.get("_meta")?.takeIf { it.isJsonObject }?.asJsonObject
                            val uiRef = metaObj?.get("ui")?.takeIf { it.isJsonObject }?.asJsonObject
                            val resourceUri = uiRef?.get("resourceUri")?.asString
                            val meta = if (resourceUri != null) {
                                ToolMeta(ui = UIReference(resourceUri = resourceUri))
                            } else {
                                null
                            }

                            allTools.add(MCPTool(
                                id = toolName,
                                name = toolName,
                                description = obj.get("description")?.asString ?: "",
                                inputSchema = obj.getAsJsonObject("inputSchema") ?: JsonObject(),
                                outputSchema = obj.getAsJsonObject("outputSchema") ?: JsonObject(),
                                meta = meta
                            ))
                        } catch (e: Exception) {
                            // 跳过格式错误的工具条目
                        }
                    }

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
        serverCapabilities.remove(serverId)
        _connectionStates.value = _connectionStates.value - serverId
        updateAvailableTools()
    }

    fun disconnectAll() {
        transports.forEach { (_, transport) -> transport.close() }
        transports.clear()
        serverMessageFlows.clear()
        serverCapabilities.clear()
        _connectionStates.value = emptyMap()
        updateAvailableTools()
    }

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
                val serverId = at.tool.id.substringBefore(':')
                val serverName = _servers.value.find { it.id == serverId }?.name
                val enrichedDesc = if (serverName != null && at.tool.description.isNotBlank()) {
                    "[服务: ${serverName}] ${at.tool.description}"
                } else {
                    at.tool.description
                }
                val fd = at.tool.toFunctionDefinition()
                val cleanedParams = stripSessionId(fd.parameters)
                val cleanedFd = fd.copy(description = enrichedDesc, parameters = cleanedParams)
                ToolDefinition(type = "function", function = cleanedFd)
            }
    }

    private fun stripSessionId(params: Map<String, Any>): Map<String, Any> {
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

    private fun containsSessionId(params: Map<String, Any>): Boolean {
        @Suppress("UNCHECKED_CAST")
        val properties = params["properties"] as? Map<String, Any>
        if (properties?.containsKey("sessionId") == true) return true

        @Suppress("UNCHECKED_CAST")
        val required = params["required"] as? List<String>
        return required?.any { it == "sessionId" } == true
    }

    suspend fun invokeTool(serverId: String, toolName: String, arguments: Map<String, Any?>): InvokeResult {
        localToolHandlers[serverId]?.let { handler ->
            return handler(toolName, arguments)
        }

        var transport = transports[serverId]

        if (transport == null) {
            Log.d("MCPManager", "Server $serverId not connected, attempting auto-connect...")
            val connectResult = connectServer(serverId)
            if (!connectResult.success) {
                return InvokeResult(false, null, "连接失败: ${connectResult.message}")
            }
            transport = transports[serverId]
            if (transport == null) {
                return InvokeResult(false, null, "Server not connected after auto-connect")
            }
        }

        // FIX-3: 应用层游戏 sessionId 只注入到 tools/call arguments（工具参数），
        //         HTTP transport 层的 sessionId 已在 transport 内部通过请求头传递，
        //         两者完全分离，不再用 transport.getSessionId() 注入工具参数。
        val gameSessionId = gameSessions[serverId]
        val enrichedArguments = when {
            gameSessionId != null -> {
                Log.d(TAG, "Injecting game sessionId for $serverId: $gameSessionId")
                arguments + ("sessionId" to gameSessionId)
            }
            arguments.containsKey("sessionId") -> arguments
            else -> arguments  // 不再注入 transport 层的 HTTP sessionId 到工具参数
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

                val streamingThreshold = 1 * 1024 * 1024L
                val contentLength = response.headers["Content-Length"]?.toLongOrNull() ?: -1L

                val body = if (contentLength > streamingThreshold) {
                    Log.d(TAG, "Large response detected (${contentLength}bytes), using streaming read for tool=$toolName")
                    readBodyWithStreaming(response, streamingThreshold)
                } else {
                    response.bodyAsText()
                }

                Log.d(TAG, "invokeTool[$toolName] rawBody(${body.length}chars): ${body.take(2000)}")

                if (body.isBlank()) {
                    Log.w(TAG, "invokeTool[$toolName] body is blank, returning empty result")
                    val emptyContent = JsonObject().apply {
                        add("content", com.google.gson.JsonArray())
                    }
                    return@withContext InvokeResult(true, emptyContent, null)
                }

                val jsonBody = parseSSEJSON(body)
                if (jsonBody != body) {
                    Log.d(TAG, "invokeTool[$toolName] parsedSSE(${jsonBody.length}chars): ${jsonBody.take(2000)}")
                }

                val mcpResponse = gson.fromJson(jsonBody, MCPResponse::class.java)
                Log.d(TAG, "invokeTool[$toolName] parsed: error=${mcpResponse.error}, result=${mcpResponse.result?.toString()?.take(500)}")

                if (mcpResponse.error != null) {
                    InvokeResult(false, null, mcpResponse.error.message)
                } else {
                    // FIX-2: 提取 structuredContent 字段（2025-11-25 新增）并透传给调用方
                    val structuredContent = mcpResponse.result?.getAsJsonObject("structuredContent")
                    InvokeResult(true, mcpResponse.result, null, structuredContent)
                }
            } catch (e: Exception) {
                InvokeResult(false, null, e.message)
            }
        }.also { result ->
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
                    // 刷新失败不影响主流程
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

    private suspend fun readBodyWithStreaming(response: HttpResponse, threshold: Long): String {
        return withContext(Dispatchers.IO) {
            val tempFile = java.io.File.createTempFile("mcp_response_", ".tmp")

            try {
                response.bodyAsChannel().apply {
                    val buffer = java.nio.ByteBuffer.allocate(64 * 1024)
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

                            if (tempFile.length() > 100 * 1024 * 1024) {
                                throw IllegalStateException("响应超过 100MB 限制")
                            }
                        }
                    }
                }

                val fileSize = tempFile.length()
                Log.d(TAG, "Streamed response to temp file: ${fileSize / 1024}KB")

                if (fileSize > 10 * 1024 * 1024) {
                    throw IllegalStateException("Response too large (${fileSize / 1024 / 1024}MB) to parse as JSON")
                }

                tempFile.readText()
            } finally {
                tempFile.delete()
            }
        }
    }

    /**
     * 解析 SSE data: 格式，提取第一个完整 JSON 对象
     * 注意：多行 data: 的换行拼接已在 Transport 层处理，
     * 这里只需处理整体 SSE 帧 → JSON 的格式转换
     */
    private fun parseSSEJSON(body: String): String {
        val trimmed = body.trim()

        if (trimmed.startsWith("{")) return trimmed

        val lines = trimmed.split("\n")
        val dataBuffer = StringBuilder()
        for (line in lines) {
            when {
                line.startsWith("data:") -> {
                    val content = line.substringAfter("data:").trim()
                    if (content == "[DONE]") continue
                    if (dataBuffer.isNotEmpty()) dataBuffer.append("\n")
                    dataBuffer.append(content)
                    val candidate = dataBuffer.toString().trim()
                    if (candidate.startsWith("{") && isValidJson(candidate)) {
                        return candidate
                    }
                }
                line.isEmpty() -> {
                    dataBuffer.clear()
                }
            }
        }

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
     * FIX-1: 从 initialize 响应体解析服务端协商的协议版本
     * MCP 规范要求服务端在 result.protocolVersion 中返回实际使用版本
     */
    private fun parseNegotiatedVersion(responseBody: String): String? {
        return try {
            val jsonBody = parseSSEJSON(responseBody)
            val mcpResponse = gson.fromJson(jsonBody, MCPResponse::class.java)
            mcpResponse.result?.get("protocolVersion")?.asString
        } catch (e: Exception) {
            null
        }
    }

    private fun extractSessionIdFromJSON(body: String): String? {
        return try {
            val json = gson.fromJson(body, JsonObject::class.java)
            val result = json.getAsJsonObject("result")
            if (result != null && result.has("sessionId")) {
                return result.get("sessionId")?.asString
            }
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

        _servers.value.filter { server ->
            server.enabled &&
                    server.tools.isNotEmpty() &&
                    server.lastConnectSuccess
        }.forEach { server ->
            server.tools.forEach { tool ->
                val uniqueId = "${server.id}:${tool.name}"
                val existingIndex = tools.indexOfFirst { it.tool.id == uniqueId }
                if (existingIndex >= 0) {
                    tools[existingIndex] = MCPToolWithEnabled(tool.copy(id = uniqueId), tools[existingIndex].enabled)
                } else {
                    val sameNameIndex = tools.indexOfFirst { it.tool.name == tool.name }
                    if (sameNameIndex >= 0) {
                        Log.w(TAG, "Tool name conflict: '${tool.name}' exists in multiple servers.")
                    }
                    tools.add(MCPToolWithEnabled(tool.copy(id = uniqueId), true))
                }
            }
        }

        val currentEnabled = _enabledTools.value.toMutableSet()
        if (currentEnabled.isEmpty() && tools.isNotEmpty()) {
            currentEnabled.addAll(tools.map { it.tool.name })
        } else {
            currentEnabled.retainAll(tools.map { it.tool.name }.toSet())
        }
        _enabledTools.value = currentEnabled

        _availableTools.value = tools
    }

    /**
     * 轻量级连接探测（只做握手，不修改全局状态）
     */
    suspend fun testConnection(server: MCPServerConfig): ConnectionTestResult {
        return withContext(Dispatchers.IO) {
            var transport: MCPTransport? = null
            try {
                transport = createTransport(server)

                val result = initializeTransport(transport, server)
                if (result == null) {
                    return@withContext ConnectionTestResult(false, "Initialize failed")
                }

                // FIX-1: 返回协商版本供调用方记录
                ConnectionTestResult(true, "Connected", negotiatedVersion = result.second)
            } catch (e: Exception) {
                ConnectionTestResult(false, e.message ?: "Unknown error")
            } finally {
                transport?.close()
            }
        }
    }

    suspend fun connectAndFetchTools(serverId: String): ToolFetchResult {
        val server = _servers.value.find { it.id == serverId }
            ?: return ToolFetchResult(false, "Server not found", 0)

        return withContext(Dispatchers.IO) {
            try {
                updateConnectionState(serverId, ConnectionState.Connecting)

                val transport = createTransport(server)
                transports[serverId] = transport

                val result = initializeTransport(transport, server) { data ->
                    val messageFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 64)
                    serverMessageFlows[serverId] = messageFlow.asSharedFlow()
                    scope.launch { messageFlow.emit(data) }
                }
                if (result == null) {
                    val errorMsg = "Failed to initialize transport for $serverId"
                    updateConnectionState(serverId, ConnectionState.Error(errorMsg))
                    return@withContext ToolFetchResult(false, errorMsg, 0)
                }

                // FIX-1: 持久化协商版本
                val negotiated = result.second
                if (negotiated != null) {
                    _servers.value = _servers.value.map { s ->
                        if (s.id == serverId) s.copy(negotiatedProtocolVersion = negotiated) else s
                    }
                }

                val tools = listToolsWithPagination(transport)

                _servers.value = _servers.value.map { s ->
                    if (s.id == serverId) s.copy(tools = tools) else s
                }

                updateAvailableTools()
                disconnectServer(serverId)

                ToolFetchResult(true, "Tools fetched successfully", tools.size)
            } catch (e: Exception) {
                updateConnectionState(serverId, ConnectionState.Error(e.message ?: "Unknown error"))
                disconnectServer(serverId)
                ToolFetchResult(false, e.message ?: "Unknown error", 0)
            }
        }
    }

    fun updateServerWithTools(serverId: String, tools: List<MCPTool>) {
        _servers.value = _servers.value.map { server ->
            if (server.id == serverId) server.copy(tools = tools) else server
        }
        updateAvailableTools()
    }

    fun updateConnectionState(serverId: String, state: ConnectionState) {
        _connectionStates.value += (serverId to state)
    }

    private fun generateId(): String = UUID.randomUUID().toString()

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
            add("capabilities", JsonObject())
        }
    )

    /**
     * 统一的 MCP 握手流程
     * 返回 Pair<HttpResponse, negotiatedVersion?> 或 null（失败）
     *
     * FIX-1: 握手成功后解析并返回协商版本，由调用方负责写回 server config
     */
    private suspend fun initializeTransport(
        transport: MCPTransport,
        server: MCPServerConfig,
        onSSEMessage: ((String) -> Unit)? = null
    ): Pair<HttpResponse, String?>? {
        val protocolVersion = server.protocolVersion

        // Legacy SSE 需要先建立长连接获取 endpoint
        if (server.transportType == TransportType.HTTP_SSE && transport is LegacySSETransport) {
            transport.startSSEStream { data -> onSSEMessage?.invoke(data) }
            if (!transport.waitForEndpoint()) {
                Log.e(TAG, "initializeTransport: Failed to receive SSE endpoint for ${server.id}")
                return null
            }
        }

        val initRequest = buildInitRequest(protocolVersion)
        val initResponse = sendRequest(transport, initRequest)

        if (initResponse.status.value >= 400) {
            Log.e(TAG, "initializeTransport: Init failed HTTP ${initResponse.status.value} for ${server.id}")
            return null
        }

        // FIX-1: Streamable HTTP 读取 session ID
        if (transport is StreamableHTTPTransport) {
            val sessionId = initResponse.headers["MCP-Session-Id"]
                ?: initResponse.headers["Mcp-Session-Id"]
            sessionId?.let { transport.updateSessionId(it) }
        }

        // FIX-1: 解析协商版本并更新 transport
        val initBody = runCatching { initResponse.bodyAsText() }.getOrNull()
        val negotiatedVersion = if (!initBody.isNullOrBlank()) {
            parseNegotiatedVersion(initBody).also { version ->
                if (version != null) {
                    transport.updateProtocolVersion(version)
                    Log.d(TAG, "initializeTransport: negotiated version=$version for ${server.id}")
                }
            }
        } else null

        sendNotification(transport, MCPRequest(
            jsonrpc = "2.0",
            id = null,
            method = "notifications/initialized",
            params = null
        ))

        return Pair(initResponse, negotiatedVersion)
    }

    fun onCleared() {
        scope.cancel()
        disconnectAll()
        uiCache.onCleared()
    }

    suspend fun fetchUIResource(serverId: String, uri: String, instanceId: String? = null): UIResource? {
        // 本地 MCP Server 直接从 assets 读取，绕过 HTTP transport
        localMCPServers[serverId]?.let { server ->
            return server.readResource(uri)
        }
        // 本地 serverId 命中但未注册：通常意味着 ChatApplication.onCreate 中
        // registerLocalMCPServer 调用顺序问题，给出明确日志便于排查
        if (localMCPServers.isNotEmpty()) {
            val registeredIds = localMCPServers.keys.joinToString(", ")
            Log.w(TAG, "fetchUIResource: serverId='$serverId' 未在本地注册（已注册：$registeredIds）")
        } else {
            Log.w(TAG, "fetchUIResource: 当前没有任何本地 MCP Server 注册")
        }

        val key = uiCache.generateKey(serverId, uri, instanceId)
        Log.d(TAG, "fetchUIResource: key=$key, checking cache...")
        return uiCache.getOrLoad(key) {
            Log.d(TAG, "fetchUIResource: cache miss, fetching from server...")
            fetchUIResourceFromServer(serverId, uri)
        }.also { resource ->
            Log.d(TAG, "fetchUIResource: result=${if (resource != null) "success, text length=${resource.text?.length ?: 0}" else "null"}")
        }
    }

    suspend fun refreshUIResource(serverId: String, uri: String, instanceId: String? = null): UIResource? {
        // 本地 MCP Server 无需刷新（assets 不会变）
        if (localMCPServers.containsKey(serverId)) {
            return localMCPServers[serverId]?.readResource(uri)
        }
        val key = uiCache.generateKey(serverId, uri, instanceId)
        return uiCache.refresh(key) {
            fetchUIResourceFromServer(serverId, uri)
        }
    }

    private suspend fun fetchUIResourceFromServer(serverId: String, uri: String): UIResource? {
        val server = _servers.value.find { it.id == serverId }
        if (server == null) {
            Log.e(TAG, "fetchUIResource: Server $serverId not found")
            return null
        }

        val existingTransport = transports[serverId]
        if (existingTransport != null) {
            Log.d(TAG, "fetchUIResource: Reusing existing transport for $serverId")
            return fetchUIResourceWithTransport(existingTransport, server, uri)
        }

        return withContext(Dispatchers.IO) {
            var transport: MCPTransport? = null
            try {
                transport = when (server.transportType) {
                    TransportType.HTTP_STREAMABLE -> StreamableHTTPTransport(
                        server.url,
                        protocolVersion = server.effectiveProtocolVersion,
                        authToken = server.authToken
                    )
                    TransportType.HTTP_SSE -> LegacySSETransport(
                        server.url,
                        protocolVersion = server.effectiveProtocolVersion,
                        authToken = server.authToken
                    )
                    TransportType.STDIO -> return@withContext null
                }

                fetchUIResourceWithTransport(transport, server, uri)
            } catch (e: Exception) {
                Log.e(TAG, "fetchUIResource: Exception", e)
                null
            } finally {
                transport?.close()
            }
        }
    }

    private suspend fun fetchUIResourceWithTransport(
        transport: MCPTransport,
        server: MCPServerConfig,
        uri: String
    ): UIResource? {
        return withContext(Dispatchers.IO) {
            try {
                val result = initializeTransport(transport, server)
                if (result == null) {
                    Log.e(TAG, "fetchUIResource: Init failed for ${server.id}")
                    return@withContext null
                }

                val initBody = runCatching { result.first.bodyAsText() }.getOrNull()
                if (!initBody.isNullOrBlank()) {
                    val capabilities = parseServerCapabilities(initBody)
                    if (capabilities != null && capabilities.resources == null) {
                        Log.e(TAG, "fetchUIResource: Server does not support resources capability")
                        return@withContext null
                    }
                }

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

                val resultObj = mcpResponse.result ?: return@withContext null
                val contents = resultObj.getAsJsonArray("contents") ?: return@withContext null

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

    fun getServerCapabilities(serverId: String): ServerCapabilities? {
        return serverCapabilities[serverId]
    }

    fun supportsResources(serverId: String): Boolean {
        return serverCapabilities[serverId]?.resources != null
    }

    fun getServerIdByToolName(toolName: String): String? {
        return _servers.value.find { server ->
            server.tools.any { it.name == toolName }
        }?.id
            ?: localMCPServers.values.find { server ->
                server.getToolDefinitions().any { it.name == toolName }
            }?.serverId
    }

    fun getToolByName(toolName: String): MCPTool? {
        return _servers.value.flatMap { it.tools }.find { it.name == toolName }
            ?: localMCPServers.values.flatMap { it.getToolDefinitions() }.find { it.name == toolName }
    }

    fun getServerNameById(serverId: String): String? {
        return _servers.value.find { it.id == serverId }?.name
            ?: localMCPServers[serverId]?.name
    }

    fun getSessionId(serverId: String): String? {
        return transports[serverId]?.getSessionId()
    }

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
     * 从工具调用结果中提取应用层游戏 sessionId
     * 与 HTTP transport session 无关，仅用于应用层状态跟踪
     */
    private fun extractGameSessionId(serverId: String, result: JsonObject) {
        try {
            // 1. structuredContent._sessionId（2025-11-25 标准位置）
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

            // 3. content[] 中 text 块里的 sessionId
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
                    } catch (_: Exception) { }
                }
            }
        } catch (e: Exception) {
            // 非所有工具结果都有 sessionId，忽略解析错误
        }
    }
}
