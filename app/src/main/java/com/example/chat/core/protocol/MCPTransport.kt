package com.example.chat.core.protocol

import io.ktor.client.*
import io.ktor.client.engine.okhttp.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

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

    // T-03: 使用受控的 CoroutineScope，在 close() 中取消
    private val transportScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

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
        // T-03: 使用受控的 transportScope
        sseJob = transportScope.launch {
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
        transportScope.cancel()  // T-03: 取消 scope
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

    companion object {
        private const val TAG = "LegacySSETransport"
        private const val READ_TIMEOUT_MS = 30_000L  // 30s read timeout
    }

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

    // T-03: 使用受控的 CoroutineScope
    private val transportScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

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
        // T-03: 使用受控的 transportScope
        sseJob = transportScope.launch {
            try {
                val response = client.get {
                    url(baseUrl)
                    header(HttpHeaders.Accept, ContentType.Text.EventStream.toString())
                    header("MCP-Protocol-Version", protocolVersion)
                    addAuthHeader(this)  // SSE 长连接也需要鉴权
                }

                response.bodyAsChannel().let { channel ->
                    var currentEventName = ""
                    var currentEventData = StringBuilder()
                    var inEvent = false

                    while (!channel.isClosedForRead) {
                        // T-04: 使用 withTimeout 包装阻塞读取，确保超时能触发
                        val line = try {
                            withTimeout(READ_TIMEOUT_MS) { channel.readUTF8Line() }
                        } catch (e: TimeoutCancellationException) {
                            // 读超时，退出循环
                            break
                        } catch (e: Exception) {
                            null
                        }

                        if (line == null) {
                            delay(50)
                            continue
                        }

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

    suspend fun waitForEndpoint(timeoutMs: Long = 10_000): Boolean {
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
        transportScope.cancel()  // T-03: 取消 scope
        messageEndpoint = null
        sessionId = null
        client.close()
    }
}
