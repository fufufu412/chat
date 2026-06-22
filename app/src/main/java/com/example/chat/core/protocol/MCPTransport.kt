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
import androidx.core.net.toUri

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
    fun getSessionId(): String?
    // FIX-1: transport 需要能感知协商后的版本，动态更新请求头
    fun updateProtocolVersion(version: String)
    fun getProtocolVersion(): String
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
 * Streamable HTTP Transport implementation
 * 兼容 MCP spec 2025-03-26 及 2025-11-25 草案
 *
 * 主要修复：
 * FIX-1  请求头统一使用 "MCP-Session-Id"（全大写），与规范一致
 * FIX-1  支持运行时更新 protocolVersion（协商结果写回后生效）
 * FIX-3  close() 发送 DELETE session 请求优雅终止（2025-11-25）
 */
class StreamableHTTPTransport(
    private val baseUrl: String,
    private var protocolVersion: String = "2025-03-26",
    private val authToken: String? = null
) : MCPTransport {

    private val client = HttpClient(OkHttp) {
        install(HttpTimeout) {
            requestTimeoutMillis = 60_000
            connectTimeoutMillis = 30_000
            socketTimeoutMillis = 60_000
        }
    }

    private var sessionId: String? = null
    private var sseJob: Job? = null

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
            // FIX-1: 统一使用规范要求的 "MCP-Session-Id" 头名称（全大写前缀）
            sessionId?.let { header("MCP-Session-Id", it) }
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
                // FIX-1: 同上
                sessionId?.let { header("MCP-Session-Id", it) }
                addAuthHeader(this)
                setBody(json)
            }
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
                // FIX-1: 同上
                sessionId?.let { header("MCP-Session-Id", it) }
                addAuthHeader(this)
                setBody("""{"jsonrpc":"2.0","id":"${java.util.UUID.randomUUID()}","method":"ping","params":null}""")
            }
            response.status.value in 200..299 || response.status == HttpStatusCode.NoContent
        } catch (e: Exception) {
            false
        }
    }

    override fun startSSEStream(handler: (String) -> Unit) {
        if (sessionId == null) return

        stopSSEStream()
        sseJob = transportScope.launch {
            try {
                val response = client.get {
                    url(baseUrl)
                    header(HttpHeaders.Accept, "text/event-stream, application/json")
                    header("MCP-Protocol-Version", protocolVersion)
                    // FIX-1: 同上
                    header("MCP-Session-Id", sessionId!!)
                    addAuthHeader(this)
                }

                response.bodyAsChannel().let { channel ->
                    val dataBuilder = StringBuilder()

                    while (!channel.isClosedForRead) {
                        val line = channel.readUTF8Line() ?: break

                        when {
                            line.startsWith("data:") -> {
                                val dataContent = line.substringAfter("data:").trim()
                                // FIX-4: 多行 data: 之间补换行，避免拼出非法 JSON
                                if (dataBuilder.isNotEmpty()) dataBuilder.append("\n")
                                dataBuilder.append(dataContent)
                            }
                            line.isEmpty() -> {
                                if (dataBuilder.isNotEmpty()) {
                                    val data = dataBuilder.toString()
                                    handler(data)
                                    _serverMessages.tryEmit(data)
                                    dataBuilder.clear()
                                }
                            }
                            line.startsWith("event:") || line.startsWith("id:") -> {
                                // 忽略事件类型和 id 行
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

    // FIX-1: 支持协商后动态更新协议版本
    override fun updateProtocolVersion(version: String) {
        protocolVersion = version
    }

    override fun getProtocolVersion(): String = protocolVersion

    override fun getSessionId(): String? = sessionId

    // FIX-3: 优雅关闭：向服务端发送 DELETE session 通知（2025-11-25 规范）
    // FIX-4: DELETE 必须在 transportScope.cancel() 和 client.close() 之前完成，
    //        否则协程被取消/客户端被关闭导致 DELETE 永远无法发出，
    //        远端 session 泄露，子进程累积导致 MCP 代理卡死
    override fun close() {
        val sid = sessionId
        if (sid != null) {
            runBlocking {
                withTimeoutOrNull(3000) {
                    try {
                        client.delete {
                            url(baseUrl)
                            header("MCP-Protocol-Version", protocolVersion)
                            header("MCP-Session-Id", sid)
                            addAuthHeader(this)
                        }
                    } catch (_: Exception) { /* 优雅关闭失败不影响本地清理 */ }
                }
            }
        }
        stopSSEStream()
        transportScope.cancel()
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
 *
 * 主要修复：
 * FIX-1  支持运行时更新 protocolVersion
 * FIX-4  多行 data: 拼接补换行符
 */
class LegacySSETransport(
    private val baseUrl: String,
    private var protocolVersion: String = "2024-11-05",
    private val authToken: String? = null
) : MCPTransport {

    companion object {
        private const val TAG = "LegacySSETransport"
        private const val READ_TIMEOUT_MS = 30_000L
    }

    private val client = HttpClient(OkHttp) {
        install(HttpTimeout) {
            requestTimeoutMillis = 60_000
            connectTimeoutMillis = 30_000
            socketTimeoutMillis = 60_000
        }
    }

    private val baseOrigin: String
    private val ssePath: String
    private var messageEndpoint: String? = null
    private var sessionId: String? = null

    private var sseJob: Job? = null

    private val transportScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _serverMessages = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 64)
    override val serverMessages: SharedFlow<String> = _serverMessages.asSharedFlow()

    init {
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

    override fun startSSEStream(handler: (String) -> Unit) {
        stopSSEStream()
        sseJob = transportScope.launch {
            try {
                val response = client.get {
                    url(baseUrl)
                    header(HttpHeaders.Accept, ContentType.Text.EventStream.toString())
                    header("MCP-Protocol-Version", protocolVersion)
                    addAuthHeader(this)
                }

                response.bodyAsChannel().let { channel ->
                    var currentEventName = ""
                    var currentEventData = StringBuilder()
                    var inEvent = false

                    while (!channel.isClosedForRead) {
                        val line = try {
                            withTimeout(READ_TIMEOUT_MS) { channel.readUTF8Line() }
                        } catch (e: TimeoutCancellationException) {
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
                                // FIX-4: 多行 data: 之间补换行符
                                if (currentEventData.isNotEmpty()) currentEventData.append("\n")
                                currentEventData.append(dataContent)
                            }
                            line.isEmpty() -> {
                                if (inEvent && currentEventData.isNotEmpty()) {
                                    parseSSELine(currentEventName, currentEventData.toString(), handler)
                                }
                                currentEventName = ""
                                currentEventData.clear()
                                inEvent = false
                            }
                            else -> {
                                // 多行 data 续行（以空格或 tab 开头）
                                if (line.startsWith(" ") || line.startsWith("\t")) {
                                    currentEventData.append(line.substring(1))
                                }
                            }
                        }
                    }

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

    private fun parseSSELine(eventName: String, data: String, handler: (String) -> Unit) {
        when (eventName) {
            "endpoint" -> {
                messageEndpoint = data.trim()
                sessionId = try {
                    val uri = "https://placeholder$data".toUri()
                    uri.getQueryParameter("sessionId")
                } catch (e: Exception) {
                    data.substringAfter("sessionId=").takeIf { it != data }?.substringBefore("&")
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
        val endpoint = messageEndpoint
            ?: throw IllegalStateException("Message endpoint not received yet.")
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
                setBody("""{"jsonrpc":"2.0","id":"${java.util.UUID.randomUUID()}","method":"ping","params":null}""")
            }
            response.status.value in 200..299 || response.status == HttpStatusCode.NoContent
        } catch (e: Exception) {
            false
        }
    }

    // FIX-1: 支持协商后动态更新协议版本
    override fun updateProtocolVersion(version: String) {
        protocolVersion = version
    }

    override fun getProtocolVersion(): String = protocolVersion

    override fun stopSSEStream() {
        sseJob?.cancel()
        sseJob = null
    }

    override fun getSessionId(): String? = sessionId

    // Legacy SSE 没有独立的 session DELETE 端点，直接关闭即可
    override fun close() {
        stopSSEStream()
        transportScope.cancel()
        messageEndpoint = null
        sessionId = null
        client.close()
    }
}
