package com.example.chat.core.protocol

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.annotations.SerializedName
import io.ktor.client.*
import io.ktor.client.engine.okhttp.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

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
    val tools: List<MCPTool> = emptyList()
)

/**
 * Transport type for MCP server connection
 */
enum class TransportType {
    /** Streamable HTTP transport (MCP spec 2025-11-25) */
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
    val outputSchema: JsonObject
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
    val error: String?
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
 * MCP Transport interface
 */
interface MCPTransport {
    val serverMessages: SharedFlow<String>
    suspend fun sendRequest(json: String): HttpResponse
    suspend fun sendNotification(json: String): Boolean
    suspend fun ping(): Boolean
    fun startSSEStream(handler: (String) -> Unit)
    fun stopSSEStream()
    fun close()
}

/**
 * HTTP 状态码转换为 MCP 错误码
 */
fun Int.toMCPErrorCode(): Int = when (this) {
    400 -> -32000  // Bad Request
    401 -> -32001  // Unauthorized
    403 -> -32002  // Forbidden
    404 -> -32004  // Not Found
    405 -> -32005  // Method Not Allowed
    500 -> -32003  // Internal Error
    else -> -32099 // Transport error
}

/**
 * Streamable HTTP Transport implementation (MCP spec 2025-11-25)
 */
class StreamableHTTPTransport(
    private val baseUrl: String,
    private val protocolVersion: String = "2025-03-26",
    private val authToken: String? = null
) : MCPTransport {

    private val client = HttpClient(OkHttp) {
        install(HttpTimeout) {
            requestTimeoutMillis = 60_000  // 60s for regular requests
            connectTimeoutMillis = 30_000
            socketTimeoutMillis = 60_000
        }
    }

    private var sessionId: String? = null
    private var sseJob: Job? = null

    private val _serverMessages = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 64)
    override val serverMessages: SharedFlow<String> = _serverMessages.asSharedFlow()

    private fun addAuthHeader(builder: HttpRequestBuilder) {
        authToken?.let { token ->
            if (token.isNotBlank()) {
                builder.header(HttpHeaders.Authorization, "Bearer $token")
            }
        }
    }

    override suspend fun sendRequest(json: String): HttpResponse {
        return client.post {
            url(baseUrl)
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Accept, "text/event-stream, application/json")
            header("MCP-Protocol-Version", protocolVersion)
            sessionId?.let { header("Mcp-Session-Id", it) }
            addAuthHeader(this)
            setBody(json)
        }
    }

    override suspend fun sendNotification(json: String): Boolean {
        return try {
            val response = client.post {
                url(baseUrl)
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "text/event-stream, application/json")
                header("MCP-Protocol-Version", protocolVersion)
                sessionId?.let { header("Mcp-Session-Id", it) }
                addAuthHeader(this)
                setBody(json)
            }
            // Accept 200, 202, 204
            response.status.value in 200..299 || response.status == HttpStatusCode.NoContent
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun ping(): Boolean {
        return try {
            val response = client.post {
                url(baseUrl)
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "application/json")
                header("MCP-Protocol-Version", protocolVersion)
                sessionId?.let { header("Mcp-Session-Id", it) }
                addAuthHeader(this)
                setBody("""{"jsonrpc":"2.0","id":null,"method":"ping","params":null}""")
            }
            response.status.value in 200..299 || response.status == HttpStatusCode.NoContent
        } catch (e: Exception) {
            false
        }
    }

    override fun startSSEStream(handler: (String) -> Unit) {
        if (sessionId == null) return

        stopSSEStream()
        sseJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                val response = client.get {
                    url(baseUrl)
                    header(HttpHeaders.Accept, "text/event-stream, application/json")
                    header("MCP-Protocol-Version", protocolVersion)
                    header("Mcp-Session-Id", sessionId!!)
                    addAuthHeader(this)
                }

                // Read SSE stream line by line
                response.bodyAsChannel().let { channel ->
                    val dataBuilder = StringBuilder()

                    while (!channel.isClosedForRead) {
                        val line = channel.readUTF8Line() ?: break

                        when {
                            line.startsWith("data:") -> {
                                // Append data content (after "data:")
                                val dataContent = line.substringAfter("data:").trim()
                                dataBuilder.append(dataContent)
                            }
                            line.isEmpty() -> {
                                // Empty line = end of event
                                if (dataBuilder.isNotEmpty()) {
                                    val data = dataBuilder.toString()
                                    handler(data)
                                    _serverMessages.tryEmit(data)
                                    dataBuilder.clear()
                                }
                            }
                            line.startsWith("event:") || line.startsWith("id:") -> {
                                // Ignore event type and id lines
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // SSE stream ended
            }
        }
    }

    override fun stopSSEStream() {
        sseJob?.cancel()
        sseJob = null
    }

    fun updateSessionId(id: String?) {
        sessionId = id
    }

    fun getSessionId(): String? = sessionId

    override fun close() {
        stopSSEStream()
        sessionId = null
        client.close()
    }
}

/**
 * Legacy HTTP+SSE Transport (MCP spec 2024-11-05)
 *
 * Flow:
 * 1. GET baseUrl -> SSE stream with endpoint in data
 * 2. POST to the endpoint from step 1
 */
class LegacySSETransport(
    private val baseUrl: String,
    private val protocolVersion: String = "2024-11-05",
    private val authToken: String? = null
) : MCPTransport {

    private val client = HttpClient(OkHttp) {
        install(HttpTimeout) {
            requestTimeoutMillis = 60_000
            connectTimeoutMillis = 30_000
            socketTimeoutMillis = 60_000
        }
    }

    // Base URL without path (e.g., "https://mcp.amap.com")
    private val baseOrigin: String
    // SSE path with query (e.g., "/sse?key=xxx")
    private val ssePath: String
    // Message endpoint received from SSE (e.g., "/mcp/message?sessionId=xxx")
    private var messageEndpoint: String? = null
    private var sessionId: String? = null

    private var sseJob: Job? = null

    private val _serverMessages = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 64)
    override val serverMessages: SharedFlow<String> = _serverMessages.asSharedFlow()

    init {
        // Parse baseUrl to extract origin and SSE path
        val url = java.net.URL(baseUrl)
        baseOrigin = "${url.protocol}://${url.host}${if (url.port != -1 && url.port != 80 && url.port != 443) ":${url.port}" else ""}"
        ssePath = url.path + (if (url.query != null) "?${url.query}" else "")
    }

    private fun addAuthHeader(builder: HttpRequestBuilder) {
        authToken?.let { token ->
            if (token.isNotBlank()) {
                builder.header(HttpHeaders.Authorization, "Bearer $token")
            }
        }
    }

    /**
     * Start SSE stream FIRST to get the message endpoint
     * Returns when endpoint is received or timeout
     */
    override fun startSSEStream(handler: (String) -> Unit) {
        stopSSEStream()
        sseJob = CoroutineScope(Dispatchers.IO).launch {
            var lastReadTime = System.currentTimeMillis()
            val readTimeout = 30_000L // 30s timeout for reading

            try {
                val response = client.get {
                    url(baseUrl)
                    header(HttpHeaders.Accept, ContentType.Text.EventStream.toString())
                    header("MCP-Protocol-Version", protocolVersion)
                }

                response.bodyAsChannel().let { channel ->
                    var currentEventName = ""
                    var currentEventData = StringBuilder()
                    var inEvent = false

                    while (!channel.isClosedForRead) {
                        // Check for read timeout
                        if (System.currentTimeMillis() - lastReadTime > readTimeout) {
                            break
                        }

                        val line = try {
                            channel.readUTF8Line()
                        } catch (e: Exception) {
                            null
                        }

                        if (line == null) {
                            delay(50)
                            continue
                        }

                        lastReadTime = System.currentTimeMillis()

                        when {
                            line.startsWith("event:") -> {
                                currentEventName = line.substringAfter("event:").trim()
                                inEvent = true
                            }
                            line.startsWith("data:") -> {
                                val dataContent = line.substringAfter("data:").trim()
                                currentEventData.append(dataContent)
                            }
                            line.isEmpty() -> {
                                // Empty line = end of event
                                if (inEvent && currentEventData.isNotEmpty()) {
                                    parseSSELine(currentEventName, currentEventData.toString(), handler)
                                }
                                currentEventName = ""
                                currentEventData.clear()
                                inEvent = false
                            }
                            else -> {
                                // Multi-line data continuation (starts with space/tab)
                                if (line.startsWith(" ") || line.startsWith("\t")) {
                                    currentEventData.append(line.substring(1))
                                }
                            }
                        }
                    }

                    // Process any remaining data at end of stream
                    if (inEvent && currentEventData.isNotEmpty()) {
                        parseSSELine(currentEventName, currentEventData.toString(), handler)
                    }
                }
            } catch (e: Exception) {
                // SSE stream ended or failed
            }
        }
    }

    suspend fun waitForEndpoint(timeoutMs: Long = 10_0000): Boolean {
        val start = System.currentTimeMillis()
        while (messageEndpoint == null) {
            if (System.currentTimeMillis() - start > timeoutMs) {
                return false
            }
            delay(1000)
        }
        return true
    }

    private fun parseSSEData(data: String, handler: (String) -> Unit) {
        // Parse SSE data which may contain multiple events separated by \n\n
        // Each event has format: event: type\ndata: content\n\n
        val events = data.split("\n\n")
        for (event in events) {
            if (event.isBlank()) continue

            var eventName = ""
            var eventData = StringBuilder()

            // Split by single newlines within each event
            val lines = event.split("\n")
            for (line in lines) {
                when {
                    line.startsWith("event:") -> {
                        eventName = line.substringAfter("event:").trim()
                    }
                    line.startsWith("data:") -> {
                        val dataContent = line.substringAfter("data:").trim()
                        eventData.append(dataContent)
                    }
                }
            }

            if (eventData.isNotEmpty()) {
                val dataStr = eventData.toString()
                when (eventName) {
                    "endpoint" -> {
                        messageEndpoint = dataStr.trim()
                        // Extract sessionId from endpoint (format: /mcp/message?sessionId=xxx)
                        dataStr.substringAfter("sessionId=").takeIf { it != dataStr }?.let {
                            sessionId = it
                        }
                    }
                    else -> {
                        if (eventName.isNotEmpty() || dataStr.isNotEmpty()) {
                            handler(dataStr)
                            _serverMessages.tryEmit(dataStr)
                        }
                    }
                }
            }
        }
    }

    /**
     * Parse a single SSE event (already separated by newlines)
     */
    private fun parseSSELine(eventName: String, data: String, handler: (String) -> Unit) {
        when (eventName) {
            "endpoint" -> {
                messageEndpoint = data.trim()
                data.substringAfter("sessionId=").takeIf { it != data }?.let {
                    sessionId = it
                }
            }
            else -> {
                if (eventName.isNotEmpty() || data.isNotEmpty()) {
                    handler(data)
                    _serverMessages.tryEmit(data)
                }
            }
        }
    }

    private fun buildMessageUrl(): String {
        val endpoint = messageEndpoint ?: throw IllegalStateException("Message endpoint not received yet. Call startSSEStream() and waitForEndpoint() first.")
        return baseOrigin + endpoint
    }

    override suspend fun sendRequest(json: String): HttpResponse {
        return client.post {
            url(buildMessageUrl())
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Accept, "text/event-stream, application/json")
            header("MCP-Protocol-Version", protocolVersion)
            addAuthHeader(this)
            setBody(json)
        }
    }

    override suspend fun sendNotification(json: String): Boolean {
        return try {
            val response = client.post {
                url(buildMessageUrl())
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "text/event-stream, application/json")
                header("MCP-Protocol-Version", protocolVersion)
                addAuthHeader(this)
                setBody(json)
            }
            // Accept 200, 202, 204
            response.status.value in 200..299 || response.status == HttpStatusCode.NoContent
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun ping(): Boolean {
        return try {
            val response = client.post {
                url(buildMessageUrl())
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "application/json")
                header("MCP-Protocol-Version", protocolVersion)
                addAuthHeader(this)
                setBody("""{"jsonrpc":"2.0","id":null,"method":"ping","params":null}""")
            }
            response.status.value in 200..299 || response.status == HttpStatusCode.NoContent
        } catch (e: Exception) {
            false
        }
    }

    override fun stopSSEStream() {
        sseJob?.cancel()
        sseJob = null
    }

    override fun close() {
        stopSSEStream()
        messageEndpoint = null
        sessionId = null
        client.close()
    }
}

/**
 * Convert MCP tool to OpenAI function definition format
 */
fun MCPTool.toFunctionDefinition(): FunctionDefinition {
    val parameters = mutableMapOf<String, Any>()
    val required = mutableListOf<String>()

    inputSchema.getAsJsonArray("required")?.forEach {
        required.add(it.asString)
    }

    val properties = mutableMapOf<String, Map<String, Any>>()
    inputSchema.getAsJsonObject("properties")?.let { propsObj ->
        propsObj.entrySet().forEach { (key, value) ->
            if (value.isJsonObject) {
                val propObj = value.asJsonObject
                val propMap = mutableMapOf<String, Any>()
                propObj.get("type")?.let { propMap["type"] = it.asString }
                propObj.get("description")?.let { propMap["description"] = it.asString }
                properties[key] = propMap
            }
        }
    }

    parameters["type"] = "object"
    parameters["properties"] = properties
    if (required.isNotEmpty()) {
        parameters["required"] = required
    }

    return FunctionDefinition(name = name, description = description, parameters = parameters)
}

/**
 * Convert MCP tool to OpenAI ToolDefinition format
 */
fun MCPTool.toToolDefinition(): ToolDefinition {
    return ToolDefinition(type = "function", function = toFunctionDefinition())
}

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

    // 本地工具调用处理器 (用于本地MCP服务器如Android工具)
    private val localToolHandlers = ConcurrentHashMap<String, suspend (toolName: String, arguments: Map<String, Any?>) -> InvokeResult>()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    companion object {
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
                val initRequest = MCPRequest(
                    jsonrpc = "2.0",
                    id = generateId(),
                    method = "initialize",
                    params = JsonObject().apply {
                        addProperty("protocolVersion", protocolVersion)
                        add("clientInfo", JsonObject().apply {
                            addProperty("name", "ai-chat-android")
                            addProperty("version", "1.0.0")
                        })
                    }
                )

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
                if (transport is StreamableHTTPTransport) {
                    // Try header first
                    initResponse.headers["Mcp-Session-Id"]?.let { sessionId ->
                        transport.updateSessionId(sessionId)
                    }
                    // Also check response body for sessionId
                    if (transport.getSessionId() == null) {
                        val body = initResponse.bodyAsText()
                        if (body.isNotBlank()) {
                            val sessionIdFromBody = extractSessionIdFromJSON(body)
                            sessionIdFromBody?.let { transport.updateSessionId(it) }
                        }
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
                            allTools.add(MCPTool(
                                id = obj.get("name")?.asString ?: generateId(),
                                name = obj.get("name")?.asString ?: "",
                                description = obj.get("description")?.asString ?: "",
                                inputSchema = obj.getAsJsonObject("inputSchema") ?: JsonObject(),
                                outputSchema = obj.getAsJsonObject("outputSchema") ?: JsonObject()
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
        _connectionStates.value = _connectionStates.value - serverId
        updateAvailableTools()
    }

    fun disconnectAll() {
        transports.forEach { (_, transport) -> transport.close() }
        transports.clear()
        serverMessageFlows.clear()
        _connectionStates.value = emptyMap()
        updateAvailableTools()
    }

    suspend fun connectAllEnabled() {
        val enabledServers = _servers.value.filter { it.enabled }
        enabledServers.forEach { server ->
            if (_connectionStates.value[server.id] !is ConnectionState.Connected) {
                connectServer(server.id)
            }
        }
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
            .map { it.tool.toToolDefinition() }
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

        return withContext(Dispatchers.IO) {
            try {
                val request = MCPRequest(
                    jsonrpc = "2.0",
                    id = generateId(),
                    method = "tools/call",
                    params = JsonObject().apply {
                        addProperty("name", toolName)
                        add("arguments", gson.toJsonTree(arguments))
                    }
                )

                val response = sendRequest(transport, request)
                val body = response.bodyAsText()

                // Handle empty response (204 No Content)
                if (body.isBlank()) {
                    return@withContext InvokeResult(true, null, null)
                }

                // Parse SSE JSON if needed
                val jsonBody = parseSSEJSON(body)
                val mcpResponse = gson.fromJson(jsonBody, MCPResponse::class.java)

                if (mcpResponse.error != null) {
                    InvokeResult(false, null, mcpResponse.error.message)
                } else {
                    InvokeResult(true, mcpResponse.result, null)
                }
            } catch (e: Exception) {
                InvokeResult(false, null, e.message)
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
     * Parse JSON from SSE data format
     * SSE format: data: {"jsonrpc": "2.0", "id": "1", "result": {...}}\n\n
     */
    private fun parseSSEJSON(body: String): String {
        // Handle SSE format: data: {...}\n\n
        // Could be multiple data: lines, we need the first complete JSON object

        val dataPattern = Regex("""data:\s*(\{.*?\})(?:\s*$|\n\n)""", RegexOption.DOT_MATCHES_ALL)
        val match = dataPattern.find(body)
        if (match != null) {
            val json = match.groupValues[1]
            if (json.isNotBlank() && json.startsWith("{")) {
                return json
            }
        }

        // Fallback: try simple line-by-line parsing
        val lines = body.split("\n")
        for (line in lines) {
            if (line.startsWith("data:")) {
                val json = line.substringAfter("data:").trim()
                if (json.isNotBlank() && json.startsWith("{")) {
                    return json
                }
            }
        }

        // If not SSE format, return as-is
        return body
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

        // Use servers with saved tools (one-time connection model - no persistent connection required)
        _servers.value.filter { server ->
            server.enabled && server.tools.isNotEmpty()
        }.forEach { server ->
            server.tools.forEach { tool ->
                val existingIndex = tools.indexOfFirst { it.tool.name == tool.name }
                if (existingIndex >= 0) {
                    tools[existingIndex] = MCPToolWithEnabled(tool, tools[existingIndex].enabled)
                } else {
                    tools.add(MCPToolWithEnabled(tool, true))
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
                val initRequest = MCPRequest(
                    jsonrpc = "2.0",
                    id = generateId(),
                    method = "initialize",
                    params = JsonObject().apply {
                        addProperty("protocolVersion", protocolVersion)
                        add("clientInfo", JsonObject().apply {
                            addProperty("name", "ai-chat-android")
                            addProperty("version", "1.0.0")
                        })
                    }
                )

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

                updateConnectionState(serverId, ConnectionState.Connected)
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

    fun onCleared() {
        scope.cancel()
        disconnectAll()
    }
}
